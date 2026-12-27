package org.openwarpkit.warped.storage

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.json.Json

internal interface WarpVault {
    fun load(): WarpData

    fun save(data: WarpData)
}

internal class ProfileVault(directory: File) : WarpVault {
    private val file = AtomicFile(File(directory, "profiles.bin"))
    private val store by lazy {
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    }

    override fun load(): WarpData {
        val bytes =
            try {
                file.readFully()
            } catch (e: FileNotFoundException) {
                if (file.baseFile.exists()) throw e
                return WarpData()
            }
        return VaultFormat.decode(bytes, checkNotNull(key()))
    }

    override fun save(data: WarpData) {
        val bytes = VaultFormat.encode(data, key() ?: createKey())
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            file.finishWrite(stream)
        } catch (t: Throwable) {
            file.failWrite(stream)
            throw t
        }
    }

    private fun key() = store.getKey(KEY_ALIAS, null) as? SecretKey

    private fun createKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val purposes = KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        generator.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, purposes)
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val KEY_ALIAS = "warped.profiles.v1"
    }
}

internal object VaultFormat {
    private val json = Json { encodeDefaults = true }
    private val header = "warped.v1".encodeToByteArray()
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val NONCE = 12
    private const val TAG_BITS = 128

    fun encode(data: WarpData, key: SecretKey): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        check(cipher.iv.size == NONCE)
        cipher.updateAAD(header)
        val clear = json.encodeToString(data).encodeToByteArray()
        return try {
            header + cipher.iv + cipher.doFinal(clear)
        } finally {
            clear.fill(0)
        }
    }

    fun decode(bytes: ByteArray, key: SecretKey): WarpData {
        val start = header.size + NONCE
        require(bytes.size >= start + TAG_BITS / 8)
        require(bytes.copyOfRange(0, header.size).contentEquals(header))
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, bytes, header.size, NONCE))
        cipher.updateAAD(header)
        val clear = cipher.doFinal(bytes, start, bytes.size - start)
        return try {
            json.decodeFromString<WarpData>(clear.decodeToString())
        } finally {
            clear.fill(0)
        }
    }
}
