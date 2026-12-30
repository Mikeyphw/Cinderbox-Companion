package com.sdvsync.mods

import android.os.Build
import android.os.Trace
import java.util.concurrent.atomic.AtomicInteger

/** Opt-in system trace annotations only; no per-mod logging or persistent telemetry. */
internal object LocalLibraryTrace {
    private val cookie = AtomicInteger()
    suspend fun <T> async(name: String, block: suspend () -> T): T {
        val token = if (Build.VERSION.SDK_INT >= 29 && Trace.isEnabled()) cookie.incrementAndGet().also {
            Trace.beginAsyncSection(name, it)
        } else null
        try { return block() }
        finally { if (token != null && Build.VERSION.SDK_INT >= 29) Trace.endAsyncSection(name, token) }
    }

    fun counters(work: InventoryWorkCounters.Snapshot) {
        if (Build.VERSION.SDK_INT < 29 || !Trace.isEnabled()) return
        Trace.setCounter("CBUX08:fullDisplay", work.fullDisplay)
        Trace.setCounter("CBUX08:scopedDisplay", work.scopedDisplay)
        Trace.setCounter("CBUX08:strictInventory", work.strictInventory)
        Trace.setCounter("CBUX08:catalogInventory", work.catalogInventory)
        Trace.setCounter("CBUX08:directManifestReads", work.directManifestReads)
        Trace.setCounter("CBUX08:directManifestBytes", work.directManifestBytes)
        Trace.setCounter("CBUX08:scopedWitnessMoves", work.scopedWitnessMoves)
    }
}
