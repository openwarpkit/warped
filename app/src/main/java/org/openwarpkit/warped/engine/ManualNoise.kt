package org.openwarpkit.warped.engine

data class ManualNoise(
    val jc: Int,
    val jmin: Int,
    val jmax: Int,
    val i1: String = "",
    val i2: String = "",
    val i3: String = "",
    val i4: String = "",
    val i5: String = "",
) {
    internal val signatures: List<String>
        get() = listOf(i1, i2, i3, i4, i5)

    fun isValid(): Boolean =
        jc in 0..MAX_COUNT &&
            jmin in 0..MAX_PACKET &&
            jmax in jmin..MAX_PACKET &&
            signatures.all(::validSignature)

    companion object {
        const val MAX_COUNT = 128
        const val MAX_PACKET = 2048
        private const val MAX_SIGNATURE = 8192
        private val tag = Regex("""<\s*([a-z]+)(?:\s+([^<>\s]+))?\s*>""")
        private val hex = Regex("""(?:0[xX])?([0-9a-fA-F]+)""")
        private val size = Regex("""([0-9]+)(?:-([0-9]+))?""")

        private fun validSignature(input: String): Boolean {
            if (input.length > MAX_SIGNATURE || input.any { it.code > 127 }) return false
            val spec = input.trim()
            var cursor = 0
            var total = 0
            while (cursor < spec.length) {
                val match = tag.matchAt(spec, cursor) ?: return false
                val (name, value) = match.destructured
                total +=
                    when (name) {
                        "b" -> {
                            val digits = hex.matchEntire(value)?.groupValues?.get(1) ?: return false
                            if (digits.length % 2 != 0) return false
                            digits.length / 2
                        }
                        "c",
                        "t" -> if (value.isEmpty()) 4 else return false
                        "d",
                        "ds" -> if (value.isEmpty()) 0 else return false
                        "r",
                        "rd",
                        "rc",
                        "dz" -> {
                            val range = size.matchEntire(value)?.groupValues ?: return false
                            val min = range[1].toIntOrNull() ?: return false
                            val max = range[2].ifEmpty { range[1] }.toIntOrNull() ?: return false
                            if (max !in min..MAX_PACKET || (name == "dz" && range[2].isNotEmpty()))
                                return false
                            max
                        }
                        else -> return false
                    }
                if (total > MAX_PACKET) return false
                cursor = match.range.last + 1
                while (cursor < spec.length && spec[cursor].isWhitespace()) cursor++
            }
            return true
        }
    }
}
