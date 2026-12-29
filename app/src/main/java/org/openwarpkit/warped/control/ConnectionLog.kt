package org.openwarpkit.warped.control

import java.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.openwarpkit.warped.model.Noise
import org.openwarpkit.warped.model.Protocol
import org.openwarpkit.warped.model.WarpProfile

internal enum class ConnectionCode {
    STARTING,
    REGISTERING,
    SCANNING,
    GATEWAY_TIMEOUT,
    VPN_START_FAILED,
    NETWORK_MISSING,
    NO_ENDPOINT,
    DNS_FAILED,
    ENTRY_START,
    ENTRY_READY,
    ENTRY_RELEASED,
    ENTRY_CYCLE,
    ENTRY_MISSING,
    ENTRY_LIMIT,
    ENTRY_UNSUPPORTED,
    ENTRY_UNAVAILABLE,
    ENTRY_TIMEOUT,
    ENTRY_FAILED,
    ENTRY_DISCONNECTED,
    ENTRY_CLEANUP,
    HANDSHAKE,
    HANDSHAKE_REPLY,
    HANDOFF_FAILED,
    ENTRY_HANDOFF_FAILED,
    HANDSHAKE_DONE,
    HANDSHAKE_FAILED,
    SERVER_MISSING,
    UNSUPPORTED_SERVER,
    XRAY_START,
    XRAY_STOP,
    PROXY_FAILED,
    CORE_START,
    RETRY_GATEWAY,
    TIMEOUT,
    FORWARDING,
    CONNECTED,
    RECONNECTING,
    BLOCKED,
    STOPPED,
    FAILED,
    VPN_PERMISSION,
    REVOKED,
    CONFIG_ERROR,
    IP_FAILED,
    LOAD_FAILED,
    SAVE_FAILED,
    CORE_IO,
    CORE_CONFIG,
    CORE_IDENTITY,
    CORE_HANDOFF,
    CORE_PSIPHON,
    CORE_SOCKS,
    CORE_WIREGUARD,
    CORE_MASQUE,
    CORE_NO_ENDPOINT,
    CORE_EXIT_LOCATION,
    CORE_TOR,
    CORE_FAILED,
    CORE_ABI,
    CORE_BUSY,
    CORE_EXIT,
    CORE_PERMISSION,
    CORE_DNS,
    CORE_BIND_TIMEOUT,
    CORE_BIND_FAILED,
    CORE_STOP_TIMEOUT,
    INVALID_ARGUMENTS,
    INVALID_PATH,
    INVALID_BIND,
    INVALID_HANDOFF,
    INVALID_NOISE,
    MANUAL_UNAVAILABLE;

    companion object {
        private val accepted = entries.associateBy { it.name }
        private val longest = entries.maxOf { it.name.length }

        fun from(code: String): ConnectionCode =
            if (code.length > longest) FAILED else accepted[code] ?: FAILED
    }
}

internal data class ConnectionEvent(
    val sequence: Long,
    val timestamp: Instant,
    val code: ConnectionCode,
    val protocol: Protocol?,
    val obfuscated: Boolean = false,
)

class ConnectionLog internal constructor(private val clock: () -> Instant) {
    constructor() : this(Instant::now)

    private var lastSequence = 0L
    private val history = MutableStateFlow<List<ConnectionEvent>>(emptyList())
    internal val events = history.asStateFlow()

    internal fun addForProfile(code: String, profile: WarpProfile?) {
        add(
            code,
            profile?.protocol,
            profile?.protocol == Protocol.WIREGUARD && profile.noise != Noise.OFF,
        )
    }

    @Synchronized
    fun add(code: String, protocol: Protocol? = null, obfuscated: Boolean = false) {
        val entry =
            ConnectionEvent(
                ++lastSequence,
                clock(),
                ConnectionCode.from(code),
                protocol,
                obfuscated && protocol == Protocol.WIREGUARD,
            )
        history.value = history.value.takeLast(99) + entry
    }

    @Synchronized
    fun clear() {
        history.value = emptyList()
    }

    internal fun export(): String =
        events.value.joinToString("\n") { event ->
            listOfNotNull(
                    event.timestamp.toString(),
                    if (event.obfuscated) "AmneziaWG" else event.protocol?.name,
                    event.code.name,
                )
                .joinToString(" ")
        }
}
