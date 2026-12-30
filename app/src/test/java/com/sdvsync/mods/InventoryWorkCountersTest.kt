package com.sdvsync.mods

import org.junit.Assert.*
import org.junit.Test

class InventoryWorkCountersTest {
    @Test fun scanAndScopedWitnessCountersRemainSeparate() {
        val counters = InventoryWorkCounters()
        counters.directDisplay(false, 523, 0, 10_000L)
        val before = counters.snapshot()
        counters.scopedWitness(1)
        counters.prerequisiteWitness(2)
        counters.folderRead()
        val rename = counters.snapshot() - before
        assertEquals(0L, rename.fullDisplay)
        assertEquals(0L, rename.directManifestReads)
        assertEquals(1L, rename.scopedWitnessMoves)
        assertEquals(2L, rename.prerequisiteWitnesses)
        assertEquals(1L, rename.parsedFolderReads)
        counters.directDisplay(true, 1, 0, 128L)
        counters.strictStart()
        counters.strictRows(523)
        val after = counters.snapshot() - before
        assertEquals(1L, after.scopedDisplay)
        assertEquals(1L, after.strictInventory)
        assertEquals(523L, after.strictManifestRows)
        assertEquals(128L, after.directManifestBytes)
    }
}
