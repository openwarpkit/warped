package org.openwarpkit.warped.engine

import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import org.openwarpkit.warped.model.LocalProxy

enum class EngineState {
    STARTING,
    READY,
    RECONNECTING,
    STOPPED,
    FAILED,
}

data class EngineSnapshot(
    val state: EngineState,
    val handoffComplete: Boolean = false,
    val uploaded: Long = 0,
    val downloaded: Long = 0,
    val error: String? = null,
    val event: String? = null,
)

internal interface EngineSession : AutoCloseable {
    fun poll(): EngineSnapshot

    fun stop()
}

internal fun failure(code: String) = EngineSnapshot(EngineState.FAILED, error = code)

internal class EngineRequest(
    val arguments: List<String>,
    val manual: ManualNoise?,
    val udpHandoff: Boolean = false,
    val localProxy: LocalProxy? = null,
) {
    val bind = option("--bind")
    val config = option("--config")?.let(::File)
    val libraryDirectory = option("--native-lib-dir")?.let(::File)
    val handoff = option("--handshake-via") != null

    fun option(flag: String): String? {
        val i = arguments.indexOf(flag)
        return if (i >= 0) arguments.getOrNull(i + 1) else null
    }

    fun validate(): String? {
        if (arguments.size > 256 || arguments.any { it.length > 16384 || '\u0000' in it })
            return "INVALID_ARGUMENTS"
        if (
            bind == null ||
                !bind.startsWith("127.0.0.1:") ||
                bind.substringAfter(':').toIntOrNull() !in 1..65535 ||
                arguments.count { it == "--bind" } != 1
        )
            return "INVALID_BIND"
        if (
            "--http-proxy" in arguments ||
                (localProxy != null && bind != "127.0.0.1:${localProxy.primaryPort}")
        )
            return "INVALID_BIND"
        if (config?.isAbsolute != true || libraryDirectory?.isAbsolute != true)
            return "INVALID_PATH"
        val wireGuard =
            "--wg" in arguments ||
                "--wireguard" in arguments ||
                "--gool-classic" in arguments ||
                "--warp" in arguments
        if (manual != null && (!wireGuard || !manual.isValid())) return "INVALID_NOISE"
        if (
            "--handshake-via" in arguments &&
                (option("--handshake-via").isNullOrBlank() ||
                    wireGuard ||
                    arguments.any { it in incompatibleWithHandoff } ||
                    option("--ip") == "v6" ||
                    arguments.count { it == "--handshake-via" } != 1)
        )
            return "INVALID_HANDOFF"
        return null
    }

    fun coreArguments(): List<String> = buildList {
        addAll(arguments)
        localProxy?.secondaryPort?.let { port ->
            add("--http-proxy")
            add("127.0.0.1:$port")
        }
        if ("--stats" !in arguments) add("--stats")
        if ("--stats-secs" !in arguments) {
            add("--stats-secs")
            add("5")
        }
        if ((manual != null || "--noize" in arguments) && "--no-profile-retry" !in arguments)
            add("--no-profile-retry")
    }

    private companion object {
        val incompatibleWithHandoff =
            setOf("--h2", "--http2", "-6", "--psiphon-reverse", "--tor-reverse")
    }
}

class AetherEngine internal constructor(private val open: (EngineRequest) -> EngineSession) {
    constructor() : this(::openEngine)

    private var current: Long = 0
    private var session: EngineSession? = null
    private var terminal = EngineSnapshot(EngineState.STOPPED)

    @Synchronized
    fun start(
        arguments: List<String>,
        manual: ManualNoise? = null,
        udpHandoff: Boolean = false,
        localProxy: LocalProxy? = null,
    ): Long {
        check(current == 0L)
        val request = EngineRequest(arguments.toList(), manual, udpHandoff, localProxy)
        val invalid = request.validate()
        current = nextHandle.incrementAndGet()
        if (invalid != null) {
            terminal = failure(invalid)
            return current
        }
        try {
            session = open(request)
        } catch (_: IOException) {
            terminal = failure("CORE_IO")
        } catch (_: SecurityException) {
            terminal = failure("CORE_PERMISSION")
        } catch (_: UnsatisfiedLinkError) {
            terminal = failure("CORE_ABI")
        }
        return current
    }

    @Synchronized
    fun poll(handle: Long): EngineSnapshot =
        if (handle != current || handle == 0L) EngineSnapshot(EngineState.STOPPED)
        else session?.poll() ?: terminal

    @Synchronized
    fun stop(handle: Long) {
        if (handle == current && handle != 0L) session?.stop()
    }

    @Synchronized
    fun release(handle: Long) {
        if (handle != current || handle == 0L) return
        try {
            session?.close()
        } finally {
            current = 0
            session = null
            terminal = EngineSnapshot(EngineState.STOPPED)
        }
    }

    companion object {
        private val nextHandle = AtomicLong()

        fun supportsManualNoise(): Boolean = NativeBinding.available
    }
}

private fun openEngine(request: EngineRequest): EngineSession =
    when {
        NativeBinding.available -> NativeSession(request)
        request.localProxy != null -> FailedSession("CORE_ABI")
        request.option("--warped-doh") != null -> FailedSession("CORE_DNS")
        request.manual != null -> FailedSession("MANUAL_UNAVAILABLE")
        else -> CliSession(request)
    }

private class FailedSession(private val code: String) : EngineSession {
    override fun poll() = failure(code)

    override fun stop() = Unit

    override fun close() = Unit
}
