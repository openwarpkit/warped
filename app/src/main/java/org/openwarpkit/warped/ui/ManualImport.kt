package org.openwarpkit.warped.ui

import org.openwarpkit.warped.model.ManualSettings

private val noiseKeys = setOf("jc", "jmin", "jmax", "i1", "i2", "i3", "i4", "i5")

internal fun ManualSettings.importFields(config: String): ManualSettings? {
    var current = this
    var reading = true
    var interfaceSeen = false
    val seen = mutableSetOf<String>()
    for (raw in config.lineSequence()) {
        val line = raw.removePrefix("\uFEFF").substringBefore('#').substringBefore(';').trim()
        if (line.isEmpty()) continue
        if (line.startsWith('[')) {
            if (!line.endsWith(']')) return null
            reading =
                line.substring(1, line.lastIndex).trim().equals("Interface", ignoreCase = true)
            if (reading) {
                if (interfaceSeen || seen.isNotEmpty()) return null
                interfaceSeen = true
            }
            continue
        }
        if (!reading) continue
        val separator = line.indexOf('=')
        if (separator < 0) {
            if (line.takeWhile { !it.isWhitespace() }.lowercase() in noiseKeys) return null
            continue
        }
        val key = line.substring(0, separator).trim().lowercase()
        if (key !in noiseKeys) continue
        if (!seen.add(key)) return null
        val value = line.substring(separator + 1).trim()
        current =
            when (key) {
                "jc" -> current.copy(jc = value.decimal() ?: return null)
                "jmin" -> current.copy(jmin = value.decimal() ?: return null)
                "jmax" -> current.copy(jmax = value.decimal() ?: return null)
                "i1" -> current.copy(i1 = value)
                "i2" -> current.copy(i2 = value)
                "i3" -> current.copy(i3 = value)
                "i4" -> current.copy(i4 = value)
                "i5" -> current.copy(i5 = value)
                else -> return null
            }
    }
    return current.takeIf { seen.isNotEmpty() && it.toNoise().isValid() }
}

private fun String.decimal(): Int? = if (all { it in '0'..'9' }) toIntOrNull() else null
