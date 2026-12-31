package org.openwarpkit.warped.ui

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.openwarpkit.warped.R
import org.openwarpkit.warped.engine.EngineRequest
import org.openwarpkit.warped.engine.payload
import org.openwarpkit.warped.model.LocalProxy
import org.openwarpkit.warped.model.ProxyCredentials
import org.openwarpkit.warped.model.WarpSettings

class LocalProxySettingsTest {
    private val both = WarpSettings().copy(proxyMode = true)

    @Test
    fun migrationKeepsExistingSocksPortAndOnlyEnablesTheOldListener() {
        for (port in listOf(1080, 8080, 10808)) {
            val legacy =
                Json.decodeFromString<WarpSettings>("""{"proxyMode":true,"proxyPort":$port}""")
            assertEquals(LocalProxy(port), legacy.localProxy)
            assertEquals(legacy, Json.decodeFromString<WarpSettings>(Json.encodeToString(legacy)))
        }
        assertEquals(LocalProxy(1080, 8080), both.localProxy)
        assertNull(both.copy(proxyMode = false).localProxy)
    }

    @Test
    fun httpAndSocksHaveIndependentPortsAndCannotCollide() {
        val draft = ProxyDraft(both)
        draft.httpPort = "1080"
        assertEquals(R.string.warped_proxy_distinct_ports, draft.addressesError)
        draft.socks = false
        assertEquals(LocalProxy(null, 1080), draft.applyTo(both).localProxy)
        draft.http = false
        assertEquals(R.string.warped_proxy_enable_one, draft.addressesError)
        draft.socks = true
        draft.httpPort = "80000"
        assertEquals(LocalProxy(1080), draft.applyTo(both).localProxy)
        draft.http = true
        assertEquals(R.string.warped_socks_range, draft.addressesError)
        assertThrows(IllegalArgumentException::class.java) {
            both.copy(socksEnabled = false, httpEnabled = false)
        }
        assertThrows(IllegalArgumentException::class.java) { both.copy(httpPort = 1080) }
    }

    @Test
    fun loginIsSharedValidatedAndDisablesSocks4() {
        val draft = ProxyDraft(both)
        draft.socks4 = true
        assertTrue(draft.applyTo(both).allowSocks4)
        draft.login = true
        assertEquals(R.string.warped_proxy_login_missing, draft.loginError)
        draft.username = "x:y"
        assertEquals(R.string.warped_proxy_login_colon, draft.loginError)
        draft.username = "я".repeat(128)
        draft.password.edit { replace(0, length, "fixture:test") }
        assertEquals(R.string.warped_proxy_login_length, draft.loginError)
        draft.username = "тест"
        val saved = draft.applyTo(both)
        assertFalse(saved.allowSocks4)
        assertFalse(saved.toString().contains("fixture:test"))
        assertEquals(saved, Json.decodeFromString<WarpSettings>(Json.encodeToString(saved)))
        assertThrows(IllegalArgumentException::class.java) { saved.copy(allowSocks4 = true) }
        assertNull(saved.copy(proxyMode = false).localProxy)
        draft.login = false
        assertNull(draft.applyTo(saved).proxyCredentials)
    }

    @Test
    fun protectedListenersUseTheNativePayloadWithoutCommandLineCredentials() {
        val credentials = ProxyCredentials("client", "fixture-secret")
        for (proxy in
            listOf(
                LocalProxy(1080, 8080, credentials = credentials),
                LocalProxy(null, 8080, credentials = credentials),
                LocalProxy(1080),
            )) {
            val request =
                EngineRequest(
                    listOf(
                        "--bind",
                        "127.0.0.1:${proxy.primaryPort}",
                        "--config",
                        "/config",
                        "--native-lib-dir",
                        "/lib",
                    ),
                    null,
                    localProxy = proxy,
                )
            val body = Json.parseToJsonElement(request.payload().decodeToString()).jsonObject
            val arguments = body.getValue("arguments").jsonArray.map { it.jsonPrimitive.content }
            val options = body.getValue("local_proxy").jsonObject
            assertEquals(
                proxy.socksPort == null,
                options.getValue("http_only").jsonPrimitive.boolean,
            )
            assertEquals(proxy.secondaryPort != null, "--http-proxy" in arguments)
            if (proxy.secondaryPort != null)
                assertEquals("127.0.0.1:8080", arguments[arguments.indexOf("--http-proxy") + 1])
            assertFalse(arguments.toString().contains(credentials.password))
            assertFalse(proxy.toString().contains(credentials.password))
            assertEquals(
                proxy.credentials?.password,
                options["credentials"]?.jsonObject?.get("password")?.jsonPrimitive?.content,
            )
        }
        val vpn = EngineRequest(listOf("--bind", "127.0.0.1:40712"), null)
        assertFalse(vpn.payload().decodeToString().contains("local_proxy"))
    }
}
