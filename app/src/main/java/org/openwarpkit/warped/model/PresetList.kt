package org.openwarpkit.warped.model

import org.openwarpkit.warped.engine.ManualNoise
import org.openwarpkit.warped.engine.QuicInitial

internal class PresetList
private constructor(val file: String, private val normalize: (String) -> String?) {
    private val bundled by lazy {
        checkNotNull(PresetList::class.java.getResourceAsStream("/warped-$file"))
            .bufferedReader()
            .use { parse(it.readText()) }
    }

    @Volatile private var updated: List<String>? = null

    fun parse(text: String): List<String> {
        require(text.length in 1..MAX_BYTES)
        val values = linkedSetOf<String>()
        for (row in text.removePrefix("\uFEFF").lineSequence()) {
            val value = row.trim()
            if (value.isEmpty()) continue
            values.add(requireNotNull(normalize(value)))
            require(values.size <= 4096)
        }
        require(values.size >= 2)
        return values.toList()
    }

    fun replace(text: String?) {
        val next = text?.let(::parse)
        if (updated != next) updated = next
    }

    fun choose(previous: String): String {
        val values = updated ?: bundled
        val index = values.indexOf(previous)
        if (index < 0) return values.random()
        val candidate = (0 until values.lastIndex).random()
        return values[if (candidate < index) candidate else candidate + 1]
    }

    companion object {
        const val MAX_BYTES = 512 * 1024

        fun domains() = PresetList("domains.txt", QuicInitial::domain)

        private val signature = Regex("<b 0x[0-9a-fA-F]+>")

        fun signatures() =
            PresetList("i1.txt") { value ->
                value.takeIf {
                    it.length <= ManualNoise.MAX_PACKET * 2 + 6 &&
                        signature.matches(it) &&
                        it.length % 2 == 0
                }
            }
    }
}
