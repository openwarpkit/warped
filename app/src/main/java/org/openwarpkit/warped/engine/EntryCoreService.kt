package org.openwarpkit.warped.engine

import android.content.Context
import java.io.IOException

class EntryCore0 : ProcessCoreService("entry0")

class EntryCore1 : ProcessCoreService("entry1")

class EntryCore2 : ProcessCoreService("entry2")

class EntryCore3 : ProcessCoreService("entry3")

private val entryServices =
    listOf(
        EntryCore0::class.java,
        EntryCore1::class.java,
        EntryCore2::class.java,
        EntryCore3::class.java,
    )

internal val entryCapacity: Int
    get() = entryServices.size

internal fun Context.entryEngine(slot: Int): AetherEngine {
    if (!NativeBinding.available) throw IOException("CORE_ABI")
    val service = entryServices[slot]
    val app = applicationContext
    return AetherEngine { request ->
        ProcessCoreSession.open(app, request, service, "CORE_IO")
    }
}
