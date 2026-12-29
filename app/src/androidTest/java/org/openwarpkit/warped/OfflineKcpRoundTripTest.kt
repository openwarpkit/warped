package org.openwarpkit.warped

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.DataInputStream
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.runBlocking
import libXray.LibXray
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.openwarpkit.warped.subscription.SubscriptionImporter
import org.openwarpkit.warped.subscription.XrayHandshakeHelper

@RunWith(AndroidJUnit4::class)
class OfflineKcpRoundTripTest {
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

    @Test(timeout = 35_000)
    fun vlessOverKcpCarriesBytesInBothDirections() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("warpedOfflineKcp") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        requireOfflineEmulator(context)
        check(context.packageName == "org.openwarpkit.warped.debug")
        assertFalse(running())
        ServerSocket(0, 1, loopback).use { receiver ->
            receiver.soTimeout = 6_000
            val udpPort = DatagramSocket(0, loopback).use { it.localPort }
            val fixture = Fixture(receiver.localPort, udpPort)
            val server = requireNotNull(SubscriptionImporter().importSource(fixture.link).selected)
            val helper = XrayHandshakeHelper(fixture::invoke)
            try {
                val entry = URI(helper.start(server))
                check(entry.host == loopback.hostAddress && entry.port != receiver.localPort)
                assertTrue(running())
                exchange(entry.port, receiver)
            } finally {
                helper.stop()
            }
        }
        assertFalse(running())
    }

    private fun running(): Boolean {
        val response = JSONObject(LibXray.invoke("""{"apiVersion":3,"method":"getXrayState"}"""))
        check(response.getBoolean("success"))
        return response.getJSONObject("data").getBoolean("running")
    }

    private fun exchange(port: Int, receiver: ServerSocket) {
        val request = ByteArray(4_099) { (it * 19).toByte() }
        val response = ByteArray(2_053) { (it * 29 + 7).toByte() }
        Socket().use { client ->
            client.soTimeout = 6_000
            client.connect(InetSocketAddress(loopback, port), 3_000)
            client.getOutputStream().write(request)
            receiver.accept().use { peer ->
                check(peer.inetAddress == loopback)
                peer.soTimeout = 6_000
                assertTrue(request.contentEquals(peer.receive(request.size)))
                peer.getOutputStream().write(response)
                assertTrue(response.contentEquals(client.receive(response.size)))
            }
        }
    }

    private fun Socket.receive(length: Int): ByteArray =
        ByteArray(length).also { DataInputStream(getInputStream()).readFully(it) }

    private class Fixture(private val receiverPort: Int, private val udpPort: Int) {
        private val host = "127.0.0.1"
        private val account = UUID.randomUUID().toString()
        private val seed = UUID.randomUUID().toString()
        val link =
            "vless://$account@$host:$udpPort?type=kcp&seed=$seed&headerType=srtp&mtu=1300&tti=40"

        fun invoke(raw: String): String {
            val request = JSONObject(raw)
            if (request.getString("method") != "runXray") return LibXray.invoke(raw)
            val payload = request.getJSONObject("payload")
            val config = JSONObject(payload.getString("xrayJson"))
            val inbounds = config.getJSONArray("inbounds")
            val outbounds = config.getJSONArray("outbounds")
            check(inbounds.length() == 1 && outbounds.length() == 1)
            val entry = inbounds.getJSONObject(0)
            val client = outbounds.getJSONObject(0)
            check(entry.getString("listen") == host && entry.getInt("port") != receiverPort)
            check(client.getString("protocol") == "vless")
            val selected = client.getJSONObject("settings")
            check(selected.getString("address") == host && selected.getInt("port") == udpPort)
            check(client.getJSONObject("streamSettings").getString("network") == "kcp")
            entry
                .put("tag", "entry")
                .put("protocol", "tunnel")
                .put(
                    "settings",
                    JSONObject()
                        .put("network", "tcp")
                        .put("address", host)
                        .put("port", receiverPort),
                )
            inbounds.put(server())
            val block =
                JSONObject()
                    .put("tag", "block")
                    .put("protocol", "blackhole")
                    .put("settings", JSONObject())
            val firewall =
                JSONArray()
                    .put(receiverMatch().put("action", "allow"))
                    .put(JSONObject().put("action", "block"))
            val delivery =
                JSONObject()
                    .put("tag", "receiver")
                    .put("protocol", "freedom")
                    .put(
                        "settings",
                        JSONObject()
                            .put("redirect", "$host:$receiverPort")
                            .put("firewall", firewall),
                    )
            config.put(
                "outbounds",
                JSONArray().put(block).put(client.put("tag", "client")).put(delivery),
            )
            val rules =
                JSONArray()
                    .put(route("entry", "client"))
                    .put(route("server", "receiver"))
                    .put(
                        JSONObject()
                            .put("type", "field")
                            .put("network", "tcp,udp")
                            .put("outboundTag", "block"),
                    )
            config.put("routing", JSONObject().put("domainStrategy", "AsIs").put("rules", rules))
            payload.put("xrayJson", config.toString())
            return LibXray.invoke(request.toString())
        }

        private fun route(input: String, output: String) =
            receiverMatch()
                .put("type", "field")
                .put("inboundTag", JSONArray().put(input))
                .put("outboundTag", output)

        private fun receiverMatch() =
            JSONObject()
                .put("network", "tcp")
                .put("ip", JSONArray().put("$host/32"))
                .put("port", receiverPort.toString())

        private fun server(): JSONObject {
            val user = JSONObject().put("id", account)
            val settings =
                JSONObject().put("clients", JSONArray().put(user)).put("decryption", "none")
            val masks = JSONArray().put(mask("value", seed)).put(mask("header", "srtp"))
            val stream =
                JSONObject()
                    .put("network", "kcp")
                    .put("kcpSettings", JSONObject().put("mtu", 1300).put("tti", 40))
                    .put("finalmask", JSONObject().put("udp", masks))
            return JSONObject()
                .put("tag", "server")
                .put("listen", host)
                .put("port", udpPort)
                .put("protocol", "vless")
                .put("settings", settings)
                .put("streamSettings", stream)
        }

        private fun mask(key: String, value: String) =
            JSONObject().put("type", "mkcp-legacy").put("settings", JSONObject().put(key, value))
    }
}
