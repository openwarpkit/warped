package org.openwarpkit.warped

import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID

internal class WarpProbe {
    private val runner = InstrumentationRegistry.getInstrumentation()
    private val run = UUID.randomUUID().toString().replace("-", "")
    private val allowedQueries =
        setOf("wait", "visibility", "default", "bound", "https", "status", "a", "aaaa")

    operator fun invoke(
        api: String,
        count: Int = 1,
        spacing: Int = 5000,
        ready: Long = 0,
        offset: Int = 0,
        expected: String = "wait",
    ): Map<String, String> {
        require(api.split('-').all { it in allowedQueries })
        require(expected == "wait" || expected.matches(Regex("[a-zA-Z0-9_-]{16}")))
        val command =
            "am instrument -w -e opt warp-emulator -e run $run -e api $api -e count $count " +
                "-e spacing $spacing -e ready $ready -e offset $offset -e expected $expected " +
                "org.openwarpkit.warped.probe/.DnsCheck"
        val result = runner.uiAutomation.executeShellCommand(command)
        val reader = ParcelFileDescriptor.AutoCloseInputStream(result).bufferedReader()
        return reader.useLines { lines ->
            lines
                .filter { it.startsWith("INSTRUMENTATION_RESULT: ") }
                .map { it.substringAfter(": ") }
                .associate { it.substringBefore('=') to it.substringAfter('=') }
        }
    }
}
