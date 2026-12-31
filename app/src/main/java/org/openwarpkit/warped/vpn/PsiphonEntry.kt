package org.openwarpkit.warped.vpn

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.openwarpkit.warped.engine.CliSession
import org.openwarpkit.warped.engine.EngineRequest
import org.openwarpkit.warped.engine.EngineState

internal class PsiphonEntry {
    private var session: CliSession? = null

    suspend fun start(region: String, via: Int, directory: File, libraries: String): String =
        withContext(Dispatchers.IO) {
            check(session == null)
            val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val address = "127.0.0.1:$port"
            val args =
                listOf(
                    "--psiphon-only",
                    "--psiphon-region",
                    region,
                    "--upstream",
                    "socks5://127.0.0.1:$via",
                    "--bind",
                    address,
                    "--native-lib-dir",
                    libraries,
                    "--config",
                    directory.resolve("psiphon-entry.toml").absolutePath,
                )
            val active = CliSession(EngineRequest(args, null))
            session = active
            withTimeoutOrNull(180_000) {
                while (active.poll().state == EngineState.STARTING) delay(200)
                if (active.poll().state != EngineState.READY)
                    throw EntryException(EntryError.FAILED)
                "socks5://$address"
            } ?: throw EntryException(EntryError.TIMEOUT)
        }

    suspend fun stop() {
        val current = session ?: return
        session = null
        withContext(NonCancellable + Dispatchers.IO) { current.close() }
    }
}
