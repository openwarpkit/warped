package org.openwarpkit.warped.subscription

import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import libXray.LibXray

internal interface HandshakeHelper {
    suspend fun start(server: SubscriptionServer): String

    suspend fun stop()
}

class XrayHandshakeHelper internal constructor(private val invoke: (String) -> String) :
    HandshakeHelper {
    constructor() : this({ LibXray.invoke(it) })

    private class Session(val owner: XrayHandshakeHelper) {
        var stopPending = false
    }

    private companion object {
        val mutex = Mutex()
        var active: Session? = null
        val random = SecureRandom()
    }

    override suspend fun start(server: SubscriptionServer): String {
        val session = Session(this)
        var claimed = false
        try {
            return withContext(Dispatchers.IO) {
                mutex.withLock {
                    currentCoroutineContext().ensureActive()
                    active
                        ?.takeIf { it.stopPending }
                        ?.let { previous ->
                            if (previous.owner.running()) previous.owner.stopLocked(previous)
                            else active = null
                        }
                    if (active != null || running()) {
                        throw SubscriptionException(SubscriptionError.ALREADY_RUNNING)
                    }
                    val outbound = outbound(server)
                    val port =
                        call("getFreePorts", buildJsonObject { put("count", 1) })
                            .getValue("ports")
                            .jsonArray
                            .single()
                            .jsonPrimitive
                            .int
                    check(port in 1..65535)
                    val user = token()
                    val password = token()
                    val config = config(outbound, port, user, password)
                    currentCoroutineContext().ensureActive()
                    active = session
                    claimed = true
                    call("runXray", buildJsonObject { put("xrayJson", config.toString()) })
                    check(running())
                    currentCoroutineContext().ensureActive()
                    "socks5://$user:$password@127.0.0.1:$port"
                }
            }
        } catch (failure: Throwable) {
            if (claimed) {
                try {
                    release(session)
                } catch (_: SubscriptionException) {}
            }
            if (failure is Exception) currentCoroutineContext().ensureActive()
            when (failure) {
                is CancellationException,
                is SubscriptionException -> throw failure
                is LinkageError -> throw SubscriptionException(SubscriptionError.ENGINE_UNAVAILABLE)
                is Exception -> throw SubscriptionException(SubscriptionError.ENGINE_FAILED)
                else -> throw failure
            }
        }
    }

    override suspend fun stop() = release(null)

    private suspend fun release(session: Session?) =
        withContext(NonCancellable + Dispatchers.IO) {
            mutex.withLock {
                val current = active ?: return@withLock
                if (
                    current.owner !== this@XrayHandshakeHelper ||
                        (session != null && current !== session)
                ) {
                    return@withLock
                }
                stopLocked(current)
            }
        }

    private fun stopLocked(session: Session) {
        session.stopPending = true
        try {
            call("stopXray")
        } finally {
            if (!running()) active = null
        }
        if (active === session) throw SubscriptionException(SubscriptionError.ENGINE_FAILED)
    }

    private fun token(): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun running(): Boolean =
        (call("getXrayState")["running"] as? JsonPrimitive)
            ?.takeUnless { it.isString }
            ?.booleanOrNull ?: throw SubscriptionException(SubscriptionError.ENGINE_FAILED)

    private fun call(
        method: String,
        payload: JsonObject = buildJsonObject {},
        reason: SubscriptionError = SubscriptionError.ENGINE_FAILED,
    ): JsonObject {
        try {
            val request = buildJsonObject {
                put("apiVersion", 3)
                put("method", method)
                put("payload", payload)
            }
            val response = Json.parseToJsonElement(invoke(request.toString())).jsonObject
            if (!response.getValue("success").jsonPrimitive.boolean)
                throw SubscriptionException(reason)
            return response.getValue("data").jsonObject
        } catch (e: CancellationException) {
            throw e
        } catch (_: LinkageError) {
            throw SubscriptionException(SubscriptionError.ENGINE_UNAVAILABLE)
        } catch (_: Exception) {
            throw SubscriptionException(reason)
        }
    }

    private fun outbound(server: SubscriptionServer): JsonObject {
        val parsed = ShareLink.parse(server.link)
        if (parsed == null || parsed.id != server.id || parsed.protocol != server.protocol) {
            throw SubscriptionException(SubscriptionError.UNSUPPORTED_SERVER)
        }
        val result =
            call(
                "convertShareLinksToXrayJson",
                buildJsonObject { put("text", parsed.link) },
                SubscriptionError.UNSUPPORTED_SERVER,
            )
        val node = result.getValue("outbounds").jsonArray.single().jsonObject
        val protocol = if (parsed.protocol == "ss") "shadowsocks" else parsed.protocol
        check(node.getValue("protocol").jsonPrimitive.content == protocol)
        val uri = URI(parsed.link)
        val settings = node.getValue("settings").jsonObject
        check(settings.getValue("port").jsonPrimitive.int == uri.port)
        return buildJsonObject {
            put("protocol", protocol)
            putJsonObject("settings") {
                put("address", uri.host.removeSurrounding("[", "]"))
                put("port", uri.port)
                when (protocol) {
                    "trojan" -> put("password", uri.userInfo)
                    "shadowsocks" -> {
                        put("method", settings.getValue("method").jsonPrimitive)
                        put("password", settings.getValue("password").jsonPrimitive)
                    }
                    else -> {
                        put("id", uri.userInfo)
                        for (option in listOf("encryption", "flow", "security")) {
                            settings[option]?.let { put(option, it.jsonPrimitive) }
                        }
                    }
                }
            }
            node["streamSettings"]?.let { put("streamSettings", it.jsonObject) }
        }
    }

    private fun config(
        outbound: JsonObject,
        port: Int,
        user: String,
        password: String,
    ): JsonObject = buildJsonObject {
        putJsonObject("log") { put("logLevel", "none") }
        putJsonArray("inbounds") {
            add(
                buildJsonObject {
                    put("listen", "127.0.0.1")
                    put("port", port)
                    put("protocol", "socks")
                    putJsonObject("settings") {
                        put("auth", "password")
                        put("udp", false)
                        putJsonArray("users") {
                            add(
                                buildJsonObject {
                                    put("user", user)
                                    put("pass", password)
                                },
                            )
                        }
                    }
                },
            )
        }
        putJsonArray("outbounds") { add(outbound) }
    }
}
