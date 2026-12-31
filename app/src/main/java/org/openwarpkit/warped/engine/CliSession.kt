package org.openwarpkit.warped.engine

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private fun Closeable.closeQuietly() {
    try {
        close()
    } catch (_: IOException) {}
}

internal class CliEvents(private val address: String, private val handoff: Boolean) {
    @Volatile
    var snapshot = EngineSnapshot(EngineState.STARTING)
        private set

    private var migrated = false

    fun accept(line: String) {
        if (line.contains("[+] [handoff] moved to this line, ")) migrated = true
        if (line.endsWith("[+] psiphon is ready; $address leaves through psiphon")) {
            snapshot = snapshot.copy(state = EngineState.READY)
        } else if (line.endsWith("[+] socks5 server listening on $address")) {
            if (!handoff || migrated)
                snapshot = snapshot.copy(state = EngineState.READY, handoffComplete = handoff)
        } else if (line.endsWith("; reconnecting")) {
            migrated = false
            if (snapshot.state == EngineState.READY)
                snapshot = snapshot.copy(state = EngineState.RECONNECTING, handoffComplete = false)
        } else if (line.contains("[=] up ")) {
            val match = traffic.find(line) ?: return
            val (up, upUnit, down, downUnit) = match.destructured
            snapshot =
                snapshot.copy(
                    uploaded = maxOf(snapshot.uploaded, bytes(up, upUnit)),
                    downloaded = maxOf(snapshot.downloaded, bytes(down, downUnit)),
                )
        }
    }

    private companion object {
        val traffic = Regex("""\[=] up ([\d.]+) ([A-Za-z]+) down ([\d.]+) ([A-Za-z]+) uptime """)
        val units = listOf("B", "KiB", "MiB", "GiB", "TiB")

        fun bytes(number: String, unit: String): Long {
            val exponent = units.indexOf(unit)
            if (exponent < 0) return 0
            val value = number.toDoubleOrNull() ?: return 0
            return (value * (1L shl (10 * exponent))).toLong()
        }
    }
}

private val privateOptions =
    mapOf(
        "--handshake-via" to "AETHER_HANDSHAKE_VIA",
        "--upstream" to "AETHER_UPSTREAM",
        "--access-id" to "AETHER_ACCESS_CLIENT_ID",
        "--access-secret" to "AETHER_ACCESS_CLIENT_SECRET",
        "--access-token" to "AETHER_ACCESS_TOKEN",
        "--access-email" to "AETHER_ACCESS_EMAIL",
        "--team" to "AETHER_TEAM",
        "--organization" to "AETHER_TEAM",
    )

internal fun EngineRequest.cliBuilder(): ProcessBuilder {
    val executable = File(checkNotNull(libraryDirectory), "libaether_cli.so")
    val builder =
        ProcessBuilder(executable.absolutePath)
            .directory(checkNotNull(config).parentFile)
            .redirectErrorStream(true)
    val env = builder.environment()
    env.keys.filter { it.startsWith("AETHER_") || it == "RUST_LOG" }.forEach(env::remove)
    val options = coreArguments().iterator()
    while (options.hasNext()) {
        val option = options.next()
        val name = privateOptions[option]
        if (name == null) builder.command().add(option)
        else {
            if (!options.hasNext()) throw IOException()
            env[name] = options.next()
        }
    }
    builder.command().addAll(listOf("--log-level", "info"))
    return builder
}

internal class CliSession(request: EngineRequest) : EngineSession {
    private val events = CliEvents(checkNotNull(request.bind), request.handoff)
    private val process = request.cliBuilder().start()
    @Volatile private var stopped = false
    @Volatile private var streamFailed = false

    private val reader =
        thread(name = "warped-core-events", isDaemon = true) {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (stopped) break
                        events.accept(line)
                    }
                }
            } catch (_: IOException) {
                if (!stopped) streamFailed = true
            } finally {
                if (!stopped && process.isAlive) {
                    streamFailed = true
                    process.destroy()
                }
            }
        }

    init {
        process.outputStream.closeQuietly()
    }

    override fun poll(): EngineSnapshot =
        when {
            stopped -> EngineSnapshot(EngineState.STOPPED)
            streamFailed -> failure("CORE_IO")
            !process.isAlive -> failure("CORE_EXIT")
            else -> events.snapshot
        }

    override fun stop() {
        stopped = true
        process.destroy()
    }

    override fun close() {
        stop()
        try {
            if (!process.waitFor(750, TimeUnit.MILLISECONDS))
                process.destroyForcibly().waitFor(750, TimeUnit.MILLISECONDS)
            reader.join(500)
        } catch (_: InterruptedException) {
            process.destroyForcibly()
            Thread.currentThread().interrupt()
        } finally {
            process.inputStream.closeQuietly()
            process.errorStream.closeQuietly()
        }
    }
}
