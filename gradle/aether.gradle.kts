import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat

abstract class AetherArchive : DefaultTask() {
    @get:Input abstract val url: Property<String>
    @get:Input abstract val digest: Property<String>
    @get:Input abstract val offline: Property<Boolean>
    @get:OutputFile abstract val archive: RegularFileProperty

    @TaskAction
    fun fetch() {
        val file = archive.get().asFile
        if (file.exists() && file.hash() == digest.get()) return
        check(!offline.get()) { "Missing verified artifact: ${file.name}" }

        val part = Files.createTempFile(file.parentFile.toPath(), file.name, ".part")
        try {
            val request = URI.create(url.get()).toURL().openConnection()
            request.connectTimeout = 30_000
            request.readTimeout = 120_000
            request.getInputStream().use { input ->
                Files.newOutputStream(part).buffered().use { output ->
                    val chunk = ByteArray(64 * 1024)
                    var size = 0L
                    while (true) {
                        val count = input.read(chunk)
                        if (count == -1) break
                        size += count
                        check(size <= 64L * 1024 * 1024)
                        output.write(chunk, 0, count)
                    }
                }
            }
            check(part.toFile().hash() == digest.get()) { "Invalid digest: ${file.name}" }
            Files.move(part, file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally {
            Files.deleteIfExists(part)
        }
    }

    private fun File.hash(): String {
        val md = MessageDigest.getInstance("SHA-256")
        inputStream().buffered().use { input ->
            val chunk = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(chunk)
                if (count == -1) break
                md.update(chunk, 0, count)
            }
        }
        return HexFormat.of().formatHex(md.digest())
    }
}

val packages =
    mapOf(
        "arm64-v8a" to
            ("arm64" to "24e5ada7cab528da4c876c6686c3b67f3500a70e4a146139f18a620800c12c5f"),
        "armeabi-v7a" to
            ("armv7" to "15b30531c8357da2181f693cd4d5cc99f17db03b1b8c0f1f3493b41e73ea4581"),
        "x86_64" to
            ("x86_64" to "5e821701ff77fb083f36101e3a7ed8417a38c407e204e5ff4b270c08221652df"),
    )
val offlineBuild = gradle.startParameter.isOffline
val output = layout.buildDirectory.dir("aether")
val archives = packages.mapValues { (_, spec) ->
    val (arch, expected) = spec
    val filename = "aether-android-$arch.tar.gz"
    val target = rootProject.layout.buildDirectory.file("aether-release/$filename")
    tasks.register<AetherArchive>("fetchAether_${arch}") {
        archive.set(target)
        url.set("https://github.com/CluvexStudio/Aether/releases/download/v2.5.0/$filename")
        digest.set(expected)
        offline.set(offlineBuild)
    }
}

tasks.register<Sync>("prepareAether") {
    into(output)
    includeEmptyDirs = false
    archives.forEach { (abi, fetch) ->
        val helpers = if (abi == "armeabi-v7a") "jniLibs" else "stockHelpers"
        dependsOn(fetch)
        from(tarTree(resources.gzip(fetch.flatMap { it.archive }))) {
            include("aether", "pt/psiphon-tunnel-core", "pt/lyrebird", "LICENSES/*.txt")
            eachFile {
                path =
                    when (path) {
                        "aether" -> "jniLibs/$abi/libaether_cli.so"
                        "pt/psiphon-tunnel-core" -> "$helpers/$abi/libpsiphon.so"
                        "pt/lyrebird" -> "$helpers/$abi/liblyrebird.so"
                        else -> "assets/notices/aether/$abi/$name"
                    }
            }
        }
    }
}
