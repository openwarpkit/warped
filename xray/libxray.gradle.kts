import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile

abstract class PrepareLibXray : DefaultTask() {
    @get:Input abstract val version: Property<String>
    @get:Input abstract val archiveHash: Property<String>
    @get:Input abstract val aarHash: Property<String>
    @get:Input abstract val offline: Property<Boolean>
    @get:OutputFile abstract val aar: RegularFileProperty

    @TaskAction
    fun prepare() {
        val target = aar.get().asFile
        if (target.isFile && target.sha256() == aarHash.get()) return

        val folder = target.parentFile
        folder.mkdirs()
        val archive = folder.resolve("libxray-android.zip")
        if (!archive.isFile || archive.sha256() != archiveHash.get()) {
            check(!offline.get())
            val release = "https://github.com/XTLS/libXray/releases/download/${version.get()}"
            archive.installVerified(archiveHash.get()) { temp ->
                val connection = URI.create("$release/${archive.name}").toURL().openConnection()
                connection.connectTimeout = 30_000
                connection.readTimeout = 120_000
                connection.getInputStream().buffered().use { input ->
                    temp.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var bytes = 0L
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            bytes += count
                            check(bytes <= 80L * 1024 * 1024)
                            output.write(buffer, 0, count)
                        }
                    }
                }
            }
        }
        target.installVerified(aarHash.get()) { temp ->
            ZipFile(archive).use { zip ->
                val entry = requireNotNull(zip.getEntry("libxray-android/libXray.aar"))
                zip.getInputStream(entry).use { input ->
                    temp.outputStream().use { input.copyTo(it) }
                }
            }
        }
    }

    private fun File.installVerified(expected: String, write: (File) -> Unit) {
        val temp = File.createTempFile(name, ".part", parentFile)
        try {
            write(temp)
            check(temp.sha256() == expected)
            Files.move(temp.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temp.delete()
        }
    }

    private fun File.sha256(): String {
        val digest = MessageDigest.getInstance("SHA-256")
        inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return HexFormat.of().formatHex(digest.digest())
    }
}

val libXrayAar = rootProject.layout.projectDirectory.file("xray/build/libXray.aar")
val offlineBuild = gradle.startParameter.isOffline
val prepareLibXray =
    tasks.register<PrepareLibXray>("prepareLibXray") {
        version.set("v26.12.22")
        archiveHash.set("7625550ef0fae72b5687caf4966bb85341fd0f040c70b51d1e3aadbaac300c00")
        aarHash.set("b398aafbd8949a1596fee9dd48fbea205e4d832b56e83a3eeea5c099a9b82470")
        offline.set(offlineBuild)
        aar.set(libXrayAar)
    }

dependencies.add("implementation", files(libXrayAar).builtBy(prepareLibXray))
