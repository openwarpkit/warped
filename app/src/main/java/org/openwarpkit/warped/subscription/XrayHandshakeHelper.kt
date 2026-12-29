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
import kotlinx.serialization.json.add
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
    val udpHandoff: Boolean
        get() = false

    suspend fun start(server: SubscriptionServer): String

    suspend fun stop()
}

class XrayHandshakeHelper
internal constructor(override val udpHandoff: Boolean, private val invoke: (String) -> String) :
    HandshakeHelper {
    internal constructor(invoke: (String) -> String) : this(false, invoke)

    internal constructor(udpHandoff: Boolean) : this(udpHandoff, { LibXray.invoke(it) })

    constructor() : this(false)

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

    internal suspend fun measure(servers: List<SubscriptionServer>): List<Int?> =
        withContext(Dispatchers.IO) {
            require(servers.size in 1..5)
            mutex.withLock {
                currentCoroutineContext().ensureActive()
                if (active != null || running()) {
                    throw SubscriptionException(SubscriptionError.ALREADY_RUNNING)
                }
                val configs = servers.mapIndexedNotNull { index, server ->
                    try {
                        index to
                            buildJsonObject { putJsonArray("outbounds") { add(outbound(server)) } }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                val delays = MutableList<Int?>(servers.size) { null }
                if (configs.isEmpty()) return@withLock delays
                currentCoroutineContext().ensureActive()
                val reply =
                    call(
                        "pingBatch",
                        buildJsonObject {
                            put("timeout", 5)
                            put("url", "https://cp.cloudflare.com/")
                            putJsonArray("configs") {
                                configs.forEach { (_, config) ->
                                    add(buildJsonObject { put("xrayJson", config.toString()) })
                                }
                            }
                        },
                    )
                currentCoroutineContext().ensureActive()
                val results = reply.getValue("results").jsonArray
                if (results.size != configs.size)
                    throw SubscriptionException(SubscriptionError.ENGINE_FAILED)
                results.forEachIndexed { index, result ->
                    val item = result.jsonObject
                    if (item["success"]?.jsonPrimitive?.booleanOrNull == true) {
                        delays[configs[index].first] =
                            item["delay"]?.jsonPrimitive?.int?.takeIf { it in 0..9999 }
                    }
                }
                delays
            }
        }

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
        if (
            parsed == null ||
                parsed.protocol != server.protocol ||
                (parsed.id != server.id && ShareLink.legacyId(parsed.link) != server.id)
        ) {
            throw SubscriptionException(SubscriptionError.UNSUPPORTED_SERVER)
        }
        val input = ShareLink.xrayInput(parsed.link)
        val result =
            call(
                "convertShareLinksToXrayJson",
                buildJsonObject { put("text", input.text) },
                SubscriptionError.UNSUPPORTED_SERVER,
            )
        val node = result.getValue("outbounds").jsonArray.single().jsonObject
        val protocol =
            when (parsed.protocol) {
                "ss" -> "shadowsocks"
                "hysteria2" -> "hysteria"
                else -> parsed.protocol
            }
        check(node.getValue("protocol").jsonPrimitive.content == protocol)
        val stream = node["streamSettings"]?.jsonObject
        val expected = input.expectedMask
        val actual = stream?.get("finalmask")
        if (expected != null && actual != expected && !(protocol == "hysteria" && actual == null)) {
            throw SubscriptionException(SubscriptionError.UNSUPPORTED_SERVER)
        }
        val uri = URI(parsed.link)
        val settings = node.getValue("settings").jsonObject
        check(settings.getValue("port").jsonPrimitive.int == uri.port)
        if (protocol == "hysteria") {
            val transport = checkNotNull(stream).getValue("hysteriaSettings").jsonObject
            if (
                settings["version"]?.jsonPrimitive?.int != 2 ||
                    stream["security"]?.jsonPrimitive?.content != "tls" ||
                    stream["network"]?.jsonPrimitive?.content != "hysteria" ||
                    transport["auth"]?.jsonPrimitive?.content != uri.userInfo
            ) {
                throw SubscriptionException(SubscriptionError.UNSUPPORTED_SERVER)
            }
        }
        return buildJsonObject {
            put("protocol", protocol)
            putJsonObject("settings") {
                put("address", uri.host.removeSurrounding("[", "]"))
                put("port", uri.port)
                when (protocol) {
                    "hysteria" -> put("version", 2)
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
            if (stream != null) {
                putJsonObject("streamSettings") {
                    stream.forEach { (key, value) -> put(key, value) }
                    if (protocol == "hysteria" && expected != null) put("finalmask", expected)
                    input.heartbeatPeriod?.let { seconds ->
                        check(stream["network"]?.jsonPrimitive?.content == "ws")
                        putJsonObject("wsSettings") {
                            stream["wsSettings"]?.jsonObject?.forEach { (key, value) ->
                                put(key, value)
                            }
                            put("heartbeatPeriod", seconds)
                        }
                    }
                }
            }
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
                        put("udp", udpHandoff)
                        if (udpHandoff) put("ip", "127.0.0.1")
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
        if (udpHandoff) {
            putJsonArray("outbounds") {
                add(JsonObject(outbound + ("tag" to JsonPrimitive("warp"))))
                add(
                    buildJsonObject {
                        put("tag", "blocked")
                        put("protocol", "blackhole")
                    },
                )
            }
            putJsonObject("routing") {
                putJsonArray("rules") {
                    add(
                        buildJsonObject {
                            put("network", "udp")
                            putJsonArray("ip") {
                                for (range in
                                    listOf(192, 193, 195, 196, 197, 198, 199, 204, 36, 46)) {
                                    add("162.159.$range.0/24")
                                }
                                add("172.65.251.0/24")
                                add("188.114.96.0/22")
                            }
                            put("port", "443,500,1701,4500,4443,8443,8095")
                            put("outboundTag", "warp")
                        },
                    )
                    add(
                        buildJsonObject {
                            put("network", "udp")
                            put("outboundTag", "blocked")
                        },
                    )
                }
            }
        } else putJsonArray("outbounds") { add(outbound) }
    }
}
