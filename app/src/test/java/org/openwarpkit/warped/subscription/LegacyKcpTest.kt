package org.openwarpkit.warped.subscription

import java.net.URI
import java.net.URLDecoder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.openwarpkit.warped.model.Handshake
import org.openwarpkit.warped.model.WarpProfile
import org.openwarpkit.warped.storage.WarpData

class LegacyKcpTest {
    private val endpoint = "vless://10101010-1111-4222-8333-000000000000@127.0.0.1:9"
    private val kcp = "$endpoint?type=kcp&headerType=srtp"
    private val alternate = "$endpoint?type=grpc&serviceName=demo"
    private val source = "https://source.invalid/list"

    private fun profile(saved: Subscription) =
        WarpProfile(
            name = "WARP",
            handshake = Handshake.SUBSCRIPTION,
            subscriptionId = saved.id,
            serverId = saved.servers.first().id,
        )

    @Test
    fun transportAliasIsChangedOnlyAtTheNativeBoundary() {
        val node = requireNotNull(ShareLink.parse("$endpoint?type=gun&serviceName=demo"))
        val original = node.link
        val native = ShareLink.xrayInput(original)
        assertEquals("$endpoint?serviceName=demo&type=grpc", native.text)
        assertEquals("$endpoint?serviceName=demo&type=gun", node.link)
        assertEquals(node.id, ShareLink.parse(original)?.id)
        assertNull(native.expectedMask)
    }

    @Test
    fun noOpOptionsNeverAddMasksOrEnableRawConfiguration() {
        for (suffix in
            listOf(
                "",
                "&headerType=none",
                "&headerType=",
                "&seed=",
                "&seed=none&headerType=none",
            )) {
            val node = requireNotNull(ShareLink.parse("$endpoint?type=kcp$suffix"))
            val projection = ShareLink.xrayInput(node.link)
            assertNull(projection.expectedMask)
            assertEquals(node.link, projection.text)
        }
        assertNull(ShareLink.parse("$kcp&fm=%7B%7D"))
        assertNull(ShareLink.parse("$kcp&extra=%7B%7D"))
        val unknown = requireNotNull(ShareLink.parse("$endpoint?type=kcp&headerType=unsupported"))
        val error =
            assertThrows(SubscriptionException::class.java) {
                ShareLink.xrayInput(unknown.link)
            }
        assertEquals(SubscriptionError.UNSUPPORTED_SERVER, error.reason)
    }

    @Test
    fun generatedMasksHaveStrictOrderAndPreserveEncodedValues() {
        val node = requireNotNull(ShareLink.parse("$kcp&seed=test%2B%26%3D%2541&tti=40&mtu=1300"))
        val input = ShareLink.xrayInput(node.link)
        val settings = requireNotNull(input.expectedMask)
        val fm = URI(input.text).rawQuery.split('&').single { it.startsWith("fm=") }
        assertTrue(
            settings == Json.parseToJsonElement(URLDecoder.decode(fm.substringAfter('='), "UTF-8")),
        )
        val masks = settings.getValue("udp").jsonArray
        assertTrue(masks.size == 2)
        assertTrue(
            masks.all { it.jsonObject.getValue("type").jsonPrimitive.content == "mkcp-legacy" },
        )
        assertTrue(
            masks[0]
                .jsonObject
                .getValue("settings")
                .jsonObject
                .getValue("value")
                .jsonPrimitive
                .content == "test+&=%41",
        )
        assertEquals(
            "srtp",
            masks[1]
                .jsonObject
                .getValue("settings")
                .jsonObject
                .getValue("header")
                .jsonPrimitive
                .content,
        )
        assertTrue(input.text.contains("tti=40"))
        assertTrue(input.text.contains("mtu=1300"))
        assertFalse("seed=" in input.text)
        assertFalse("test" in input.toString())
    }

    @Test
    fun uniqueLegacyPinSurvivesRepeatedRefreshDespiteAnotherSelectedServer() = runBlocking {
        var body = "$kcp#First\n$alternate#Other"
        val importer = SubscriptionImporter { body }
        val original = importer.importSource(source)
        val pinned = profile(original)
        val selected = original.servers.last().id
        var current = original.select(selected)
        val freshNode = requireNotNull(ShareLink.parse("$kcp&seed=fixture"))
        assertNotEquals(pinned.serverId, freshNode.id)
        repeat(3) { index ->
            val renamed = "$kcp&seed=fixture#Version$index"
            body =
                if (index % 2 == 0) "$alternate#Other\n$renamed" else "$renamed\n$alternate#Other"
            current = importer.refresh(current)
            val data = WarpData().put(current).save(pinned)
            val restored = requireNotNull(data.server(pinned))
            assertEquals(original.id, current.id)
            assertEquals(selected, current.selectedId)
            assertEquals("Other", current.selected?.name)
            assertEquals(pinned.serverId, restored.id)
            assertEquals("Version$index", restored.name)
            assertTrue(freshNode.link == restored.link)
            assertEquals(restored.id, ShareLink.legacyId(restored.link))
            assertFalse(restored.toString().contains("fixture"))
        }
    }

    @Test
    fun aSingleMatchRetainsSelectionButCredentialRotationDoesNot() = runBlocking {
        var body = kcp
        val importer = SubscriptionImporter { body }
        val original = importer.importSource(source)
        val pinned = profile(original)
        var current = original
        body = "$kcp&seed=first"
        repeat(3) {
            current = importer.refresh(current)
            assertEquals(original.selectedId, current.selectedId)
            assertEquals(pinned.serverId, current.selected?.id)
        }
        body = "$kcp&seed=second"
        val changed = importer.refresh(current)
        assertNull(changed.selected)
        assertNull(WarpData().put(changed).server(pinned))
    }

    @Test
    fun droppedOrChangedMaskNeverReachesStartup() = runBlocking {
        val node = requireNotNull(ShareLink.parse("$kcp&seed=fixture"))
        for (altered in listOf(false, true)) {
            var started = false
            val helper = XrayHandshakeHelper { raw ->
                val method =
                    Json.parseToJsonElement(raw).jsonObject.getValue("method").jsonPrimitive.content
                val data =
                    when (method) {
                        "getXrayState" -> buildJsonObject { put("running", false) }
                        "convertShareLinksToXrayJson" ->
                            buildJsonObject {
                                putJsonArray("outbounds") {
                                    add(
                                        buildJsonObject {
                                            put("protocol", "vless")
                                            putJsonObject("settings") { put("port", 9) }
                                            putJsonObject("streamSettings") {
                                                put("network", "kcp")
                                                if (altered)
                                                    put(
                                                        "finalmask",
                                                        legacyKcpMask(mapOf("seed" to "other"))!!,
                                                    )
                                            }
                                        },
                                    )
                                }
                            }
                        else -> {
                            started = true
                            error("Unexpected native call")
                        }
                    }
                buildJsonObject {
                    put("success", true)
                    put("data", data)
                }
                    .toString()
            }
            val failure =
                runCatching { helper.start(node) }.exceptionOrNull() as SubscriptionException
            assertEquals(SubscriptionError.UNSUPPORTED_SERVER, failure.reason)
            assertFalse(failure.toString().contains("fixture"))
            assertFalse(started)
        }
    }

    @Test
    fun losingTheMigratedSeedCannotSelectAnUnseededReplacement() = runBlocking {
        var body = kcp
        val importer = SubscriptionImporter { body }
        val original = importer.importSource(source)
        body = "$kcp&seed=fixture"
        val migrated = importer.refresh(original)
        body = kcp
        val failure =
            runCatching { importer.refresh(migrated) }.exceptionOrNull() as SubscriptionException
        assertEquals(SubscriptionError.UNSUPPORTED_SERVER, failure.reason)
        assertTrue(migrated.selected?.link?.contains("seed=") == true)
    }

    @Test
    fun ambiguousLegacyPinsNeverChooseTheFirstResult() = runBlocking {
        var body = kcp
        val importer = SubscriptionImporter { body }
        val prior = importer.importSource(source)
        val pinned = profile(prior)
        val distinct = listOf("$kcp&seed=one", "$kcp&seed=two")
        for (ordered in listOf(distinct, distinct.reversed())) {
            body = ordered.joinToString("\n")
            val updated = importer.refresh(prior)
            assertEquals(2, updated.servers.map { it.id }.toSet().size)
            assertNull(updated.selected)
            assertNull(WarpData().put(updated).server(pinned))
        }
    }

    @Test
    fun exactMigratedMatchWinsWhenAnotherSeedAppearsLater() = runBlocking {
        var body = kcp
        val importer = SubscriptionImporter { body }
        val prior = importer.importSource(source)
        body = "$kcp&seed=one#First"
        val migrated = importer.refresh(prior)
        body = "$kcp&seed=two#Second\n$body"
        val refreshed = importer.refresh(migrated)
        assertEquals(2, refreshed.servers.size)
        assertEquals(prior.selectedId, refreshed.selectedId)
        assertEquals("First", refreshed.selected?.name)
    }
}
