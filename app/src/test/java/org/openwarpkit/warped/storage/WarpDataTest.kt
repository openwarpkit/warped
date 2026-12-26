package org.openwarpkit.warped.storage

import javax.crypto.AEADBadTagException
import javax.crypto.KeyGenerator
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.ManualSettings
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.subscription.Subscription
import org.openwarpkit.warped.subscription.SubscriptionServer

class WarpDataTest {
    private val first = WarpProfile(name = "first")
    private val other = WarpProfile(name = "next")
    private val host = SubscriptionServer("id", "server", "test", "fixture-secret")
    private val sub = Subscription("https://example.org/token", listOf(host), host.id, 1)
    private val user =
        first.copy(handshake = Handshake.SUBSCRIPTION, subscriptionId = sub.id, serverId = host.id)

    @Test
    fun preservesOrderAndDefaultWhenUpdatingAndDeleting() {
        val data = WarpData().save(first).save(other).save(first.copy(name = "updated"))
        assertEquals(first.id, data.settings.defaultId)
        assertEquals(listOf("updated", "next"), data.profiles.map { it.name })
        val updated = data.removeProfile(first.id)
        assertEquals(other.id, updated.settings.defaultId)
        assertNull(updated.removeProfile(other.id).defaultProfile)
        assertThrows(IllegalArgumentException::class.java) {
            data.save(WarpProfile(name = " UPDATED "))
        }
    }

    @Test
    fun missingServerNeverBecomesDirectOrAnotherServer() {
        val data = WarpData().put(sub).save(user)
        assertEquals(host, data.server(user))
        val updated = data.put(sub.copy(servers = listOf(host.copy(id = "other"))))
        assertNull(updated.server(user))
        val removed = updated.removeSource(sub.id)
        assertNull(removed.server(user))
        assertEquals(Handshake.SUBSCRIPTION, removed.profiles.single().handshake)
        assertThrows(IllegalArgumentException::class.java) { removed.save(user) }
    }

    @Test
    fun encryptedStateRoundTripsAndRejectsCorruptedCiphertext() {
        val data =
            WarpData(presets = mapOf("test" to ManualSettings(i3 = "<r 5>"))).put(sub).save(user)
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val bytes = VaultFormat.encode(data, key)
        assertFalse(bytes.decodeToString().contains(host.link))
        assertFalse(bytes.decodeToString().contains(sub.url!!))
        assertNotEquals(bytes.toList(), VaultFormat.encode(data, key).toList())
        assertEquals(data, VaultFormat.decode(bytes, key))
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        assertThrows(AEADBadTagException::class.java) { VaultFormat.decode(bytes, key) }
    }
}
