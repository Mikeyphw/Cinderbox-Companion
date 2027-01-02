package com.sdvsync.mods

/** Independent coverage clock: a stream of scoped events must not postpone
 * discovery of missed events or unwatched paths. Audit a bounded rotating
 * subset on complete metadata passes, even if manifest stat evidence matches. */
internal object InventoryReconcilePolicy {
    const val COVERAGE_MS = 30_000L
    const val AUDIT_BATCH = 16
    fun coverageDue(now: Long, lastCoverage: Long): Boolean =
        lastCoverage == 0L || now - lastCoverage >= COVERAGE_MS
    data class Audit(val paths: Set<String>, val next: String?)
    fun audit(paths: Collection<String>, after: String?): Audit {
        val sorted = paths.distinct().sorted()
        if (sorted.isEmpty()) return Audit(emptySet(), null)
        val start = if (after == null) 0 else sorted.indexOfFirst { it > after }.let { if (it < 0) 0 else it }
        val chosen = (sorted.drop(start) + sorted.take(start)).take(AUDIT_BATCH)
        return Audit(chosen.toSet(), chosen.last())
    }
}
