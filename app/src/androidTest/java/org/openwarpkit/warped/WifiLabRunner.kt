package org.openwarpkit.warped

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.AtomicFile
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import java.io.File
import java.util.UUID
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.storage.NoticeDismissals

internal object WifiOnlyEmulator {
    private fun shell(command: String): String {
        val fd =
            InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use {
            it.readText().trim()
        }
    }

    fun requireTestDevice() {
        check(Build.HARDWARE == "ranchu" && shell("getprop ro.kernel.qemu") == "1")
        check(shell("getprop ro.boot.qemu.avd_name") == "WarpedWifi35")
    }

    fun requireOffline() {
        requireTestDevice()
        check(shell("cmd wifi status").startsWith("Wifi is disabled"))
    }

    fun enableWifi(enabled: Boolean) {
        requireTestDevice()
        shell(
            if (enabled) "cmd wifi set-wifi-enabled enabled"
            else "cmd wifi set-wifi-enabled disabled",
        )
    }
}

class WifiLabApplication : WarpedApplication() {
    private val namespace = "wifi-session-" + UUID.randomUUID()
    private val storage by lazy {
        File(super.noBackupFilesDir, namespace).also { check(it.mkdir()) }
    }

    override fun getNoBackupFilesDir(): File = storage

    override fun getCacheDir(): File = storage

    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
        super.getSharedPreferences(
            when (name) {
                "vpn.start" -> namespace
                NoticeDismissals.FILE -> "$namespace-info"
                else -> name
            },
            mode,
        )

    fun releaseStorage() {
        check(storage.canonicalFile.parentFile == super.noBackupFilesDir.canonicalFile)
        check(storage.name == namespace)
        try {
            check(deleteSharedPreferences("$namespace-info"))
            check(deleteSharedPreferences(namespace))
        } finally {
            check(storage.deleteRecursively())
        }
    }
}

class WifiLabRunner : AndroidJUnitRunner() {
    internal lateinit var original: File
    internal lateinit var isolated: File

    fun copyIdentity(id: String) {
        check(UUID.fromString(id).toString() == id)
        val identity = File(original.canonicalFile, "identities/$id/identity-masque.toml")
        check(identity.isFile)
        check(identity.canonicalFile == identity)
        val copy = File(isolated, "identities/$id/identity-masque.toml")
        check(copy.parentFile!!.mkdirs())
        identity.copyTo(copy)
    }

    internal fun emulatorIdentity(profile: WarpProfile, entry: Boolean = false): WifiIdentity {
        WifiOnlyEmulator.requireTestDevice()
        check(UUID.fromString(profile.id).toString() == profile.id)
        check(profile.team.isEmpty() && profile.accessToken.isEmpty())
        val name =
            when (profile.protocol) {
                Protocol.WIREGUARD -> "identity.toml"
                Protocol.MASQUE_H2,
                Protocol.MASQUE_H3 -> "identity-masque.toml"
                else -> error("Unexpected emulator protocol")
            }
        val slot = if (entry) "entry-0/" else ""
        val directory = File(original.canonicalFile, "warped-wifi-fixtures")
        val saved = File(directory, if (entry) "entry-$name" else name)
        val working = File(isolated.canonicalFile, "identities/${profile.id}/$slot$name")
        check(saved.canonicalFile == saved && working.canonicalFile == working)
        return WifiIdentity(saved, working)
    }

    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application {
        original = context.noBackupFilesDir
        val testApp = WifiLabApplication::class.java
        val instance = super.newApplication(testApp.classLoader, testApp.name, context)
        isolated = instance.noBackupFilesDir
        return instance
    }
}

internal class WifiIdentity(private val saved: File, private val working: File) {
    fun prepare(): Boolean {
        val store = AtomicFile(saved)
        if (!saved.isFile) return false
        val bytes = store.readFully()
        check(bytes.isNotEmpty())
        check(working.parentFile!!.mkdirs())
        working.writeBytes(bytes)
        return true
    }

    fun retain(): Boolean {
        if (!working.isFile || working.length() == 0L) return false
        val parent = checkNotNull(saved.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        check(saved.canonicalFile == saved && working.canonicalFile == working)
        val store = AtomicFile(saved)
        val output = store.startWrite()
        try {
            working.inputStream().use { input -> input.copyTo(output) }
            store.finishWrite(output)
        } catch (failure: Throwable) {
            store.failWrite(output)
            throw failure
        }
        return true
    }
}
