package org.openwarpkit.warped

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import java.io.File
import java.util.UUID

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
        super.getSharedPreferences(if (name == "vpn.start") namespace else name, mode)

    fun releaseStorage() {
        check(storage.canonicalFile.parentFile == super.noBackupFilesDir.canonicalFile)
        check(storage.name == namespace)
        try {
            check(deleteSharedPreferences(namespace))
        } finally {
            check(storage.deleteRecursively())
        }
    }
}

class WifiLabRunner : AndroidJUnitRunner() {
    internal lateinit var original: File
    internal lateinit var isolated: File

    fun copyIdentity(id: String, virtual: Boolean) {
        check(UUID.fromString(id).toString() == id)
        val identity = File(original.canonicalFile, "identities/$id/identity-masque.toml")
        if (virtual && !identity.exists()) return
        check(identity.isFile)
        check(identity.canonicalFile == identity)
        val copy = File(isolated, "identities/$id/identity-masque.toml")
        check(copy.parentFile!!.mkdirs())
        identity.copyTo(copy)
    }

    override fun newApplication(cl: ClassLoader, className: String, context: Context): Application {
        original = context.noBackupFilesDir
        val testApp = WifiLabApplication::class.java
        val instance = super.newApplication(testApp.classLoader, testApp.name, context)
        isolated = instance.noBackupFilesDir
        return instance
    }
}
