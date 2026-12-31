package org.openwarpkit.warped.engine

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

internal object NativeBinding {
    val available: Boolean by lazy {
        try {
            System.loadLibrary("warped_core")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    external fun start(payload: ByteArray): Long

    external fun poll(handle: Long): LongArray

    external fun stop(handle: Long)

    external fun release(handle: Long)
}

internal fun EngineRequest.payload(): ByteArray = buildJsonObject {
    put("arguments", JsonArray(coreArguments().map { JsonPrimitive(it) }))
    if (udpHandoff) put("udp_handoff", true)
    localProxy?.let { proxy ->
        putJsonObject("local_proxy") {
            put("http_only", proxy.socksPort == null)
            put("allow_socks4", proxy.allowSocks4)
            proxy.credentials?.let { login ->
                putJsonObject("credentials") {
                    put("username", login.username)
                    put("password", login.password)
                }
            }
        }
    }
    manual?.let { noise ->
        putJsonObject("manual") {
            put("jc", noise.jc)
            put("jmin", noise.jmin)
            put("jmax", noise.jmax)
            put("signatures", JsonArray(noise.signatures.map { JsonPrimitive(it) }))
        }
    }
}
    .toString()
    .encodeToByteArray()

private fun nativeError(code: Long) =
    when (code) {
        1L -> "CORE_IO"
        2L -> "INVALID_ARGUMENTS"
        3L -> "CORE_CONFIG"
        4L -> "CORE_IDENTITY"
        5L -> "CORE_HANDOFF"
        6L -> "CORE_PSIPHON"
        7L -> "CORE_SOCKS"
        8L -> "CORE_WIREGUARD"
        9L -> "CORE_MASQUE"
        10L -> "CORE_NO_ENDPOINT"
        11L -> "CORE_EXIT_LOCATION"
        12L -> "CORE_TOR"
        13L -> "INVALID_NOISE"
        15L -> "CORE_DNS"
        else -> "CORE_FAILED"
    }

internal fun decodeSnapshot(values: LongArray): EngineSnapshot {
    if (values.size != 5) return failure("CORE_ABI")
    val state =
        when (values[0]) {
            0L -> EngineState.STARTING
            1L -> EngineState.READY
            2L -> EngineState.RECONNECTING
            3L -> EngineState.STOPPED
            4L -> EngineState.FAILED
            else -> return failure("CORE_ABI")
        }
    return EngineSnapshot(
        state,
        handoffComplete = state == EngineState.READY && values[1] == 1L,
        uploaded = values[2].coerceAtLeast(0),
        downloaded = values[3].coerceAtLeast(0),
        error = if (state == EngineState.FAILED) nativeError(values[4]) else null,
        event =
            if (state == EngineState.FAILED) null
            else
                when (values[4]) {
                    15L -> "DNS_FAILED"
                    16L -> "REGISTERING"
                    17L -> "SCANNING"
                    18L -> "HANDSHAKE"
                    19L -> "NO_ENDPOINT"
                    20L -> "GATEWAY_TIMEOUT"
                    21L -> "CORE_MASQUE"
                    22L -> "CORE_WIREGUARD"
                    23L -> "HANDSHAKE_REPLY"
                    24L -> "HANDOFF_FAILED"
                    else -> null
                },
    )
}

internal fun nativeSnapshot(handle: Long, poll: () -> LongArray): EngineSnapshot =
    when {
        handle > 0 -> decodeSnapshot(poll())
        handle == -1L -> failure("CORE_BUSY")
        else -> failure(nativeError(-handle))
    }

internal class NativeSession(request: EngineRequest) : EngineSession {
    private val handle =
        request.payload().let {
            try {
                NativeBinding.start(it)
            } finally {
                it.fill(0)
            }
        }

    override fun poll(): EngineSnapshot = nativeSnapshot(handle) { NativeBinding.poll(handle) }

    override fun stop() {
        if (handle > 0) NativeBinding.stop(handle)
    }

    override fun close() {
        if (handle > 0) NativeBinding.release(handle)
    }
}
