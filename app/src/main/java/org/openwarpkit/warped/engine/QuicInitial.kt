package org.openwarpkit.warped.engine

import android.annotation.SuppressLint
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.IDN
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal object QuicInitial {
    private val random = SecureRandom()
    private val salt = "38762cf7f55934b34d179ae6a4c80cadccbb7f0a".hexToByteArray()

    fun domain(input: String): String? {
        val host =
            try {
                IDN.toASCII(input.trim().removeSuffix("."), IDN.USE_STD3_ASCII_RULES).lowercase()
            } catch (_: IllegalArgumentException) {
                return null
            }
        return host.takeIf {
            it.length in 3..253 &&
                '.' in it &&
                !it.endsWith('.') &&
                it.substringAfterLast('.').any { c -> c in 'a'..'z' }
        }
    }

    @SuppressLint("GetInstance")
    private fun headerProtectionMask(initial: ByteArray, ciphertext: ByteArray): ByteArray {
        val block = Cipher.getInstance("AES/ECB/NoPadding")
        block.init(Cipher.ENCRYPT_MODE, aes(initial, "quic hp"))
        return block.doFinal(ciphertext, 3, 16)
    }

    fun generate(input: String, destinationId: Byte = random.nextInt(256).toByte()): String {
        val name = requireNotNull(domain(input))
        val dcid = byteArrayOf(destinationId)
        val payload = sniFrames(name)
        val header = encode {
            writeByte(0xc0)
            writeInt(1)
            writeByte(dcid.size)
            write(dcid)
            writeShort(0)
            varint(1 + payload.size + 16)
            writeByte(0)
        }
        val initial = expand(hmac(salt, dcid), "client in", 32)
        val aead = Cipher.getInstance("AES/GCM/NoPadding")
        aead.init(
            Cipher.ENCRYPT_MODE,
            aes(initial, "quic key"),
            GCMParameterSpec(128, expand(initial, "quic iv", 12)),
        )
        aead.updateAAD(header)
        val ciphertext = aead.doFinal(payload)
        val mask = headerProtectionMask(initial, ciphertext)
        header[0] = (header[0].toInt() xor (mask[0].toInt() and 15)).toByte()
        header[header.lastIndex] = (header.last().toInt() xor mask[1].toInt()).toByte()
        return "<b 0x${(header + ciphertext).toHexString()}>"
    }

    private fun hmac(key: ByteArray, input: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(input)
        }

    private fun expand(secret: ByteArray, label: String, count: Int): ByteArray {
        val info = encode {
            val full = "tls13 $label"
            writeShort(count)
            writeByte(full.length)
            writeBytes(full)
            writeByte(0)
            writeByte(1)
        }
        return hmac(secret, info).copyOf(count)
    }

    private fun aes(secret: ByteArray, label: String) =
        SecretKeySpec(expand(secret, label, 16), "AES")

    private fun encode(block: DataOutputStream.() -> Unit): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { it.block() }
        return bytes.toByteArray()
    }

    private fun DataOutputStream.vector(block: DataOutputStream.() -> Unit) {
        val bytes = encode(block)
        writeShort(bytes.size)
        write(bytes)
    }

    private fun DataOutputStream.varint(value: Int) {
        require(value in 0 until 0x4000)
        if (value < 64) writeByte(value) else writeShort(0x4000 or value)
    }

    private fun sniFrames(host: String): ByteArray {
        val tail = encode {
            writeInt(0)
            vector {
                writeShort(0)
                vector {
                    vector {
                        writeByte(0)
                        vector { writeBytes(host) }
                    }
                }
            }
        }
        return encode {
            writeByte(6)
            varint(0)
            varint(1)
            writeByte(1)
            writeByte(6)
            varint(38)
            varint(tail.size)
            write(tail)
        }
    }
}
