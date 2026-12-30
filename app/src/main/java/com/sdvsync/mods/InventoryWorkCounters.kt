package com.sdvsync.mods

/**
 * In-process diagnostics only. No paths, manifests, identities or user data are retained.
 * Counts observation entry points and completed direct-display work, not kernel I/O.
 */
internal class InventoryWorkCounters {
    data class Snapshot(
        val fullDisplay: Long = 0, val scopedDisplay: Long = 0,
        val strictInventory: Long = 0, val catalogInventory: Long = 0,
        val directManifestReads: Long = 0, val directManifestReuses: Long = 0,
        val directManifestBytes: Long = 0, val strictManifestRows: Long = 0,
        val parsedFolderReads: Long = 0, val scopedWitnessMoves: Long = 0,
        val prerequisiteWitnesses: Long = 0
    ) {
        operator fun minus(before: Snapshot) = Snapshot(
            fullDisplay - before.fullDisplay, scopedDisplay - before.scopedDisplay,
            strictInventory - before.strictInventory, catalogInventory - before.catalogInventory,
            directManifestReads - before.directManifestReads, directManifestReuses - before.directManifestReuses,
            directManifestBytes - before.directManifestBytes, strictManifestRows - before.strictManifestRows,
            parsedFolderReads - before.parsedFolderReads, scopedWitnessMoves - before.scopedWitnessMoves,
            prerequisiteWitnesses - before.prerequisiteWitnesses
        )
    }
    private var current = Snapshot()
    @Synchronized fun snapshot() = current
    @Synchronized fun directDisplay(scoped: Boolean, read: Int, reused: Int, bytes: Long) {
        current = current.copy(fullDisplay = current.fullDisplay + if (scoped) 0 else 1,
            scopedDisplay = current.scopedDisplay + if (scoped) 1 else 0,
            directManifestReads = current.directManifestReads + read,
            directManifestReuses = current.directManifestReuses + reused,
            directManifestBytes = current.directManifestBytes + bytes)
    }
    @Synchronized fun strictStart() { current = current.copy(strictInventory = current.strictInventory + 1) }
    @Synchronized fun strictRows(count: Int) { current = current.copy(strictManifestRows = current.strictManifestRows + count) }
    @Synchronized fun catalogStart() { current = current.copy(catalogInventory = current.catalogInventory + 1) }
    @Synchronized fun folderRead() { current = current.copy(parsedFolderReads = current.parsedFolderReads + 1) }
    @Synchronized fun scopedWitness(count: Int) { current = current.copy(scopedWitnessMoves = current.scopedWitnessMoves + count) }
    @Synchronized fun prerequisiteWitness(count: Int) { current = current.copy(prerequisiteWitnesses = current.prerequisiteWitnesses + count) }
}
