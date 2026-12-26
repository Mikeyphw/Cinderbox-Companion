package com.sdvsync.mods.api

import com.sdvsync.mods.ModDownloadRecord
import java.util.UUID

/** No credential fields. Browser tracking is not download or installation authority. */
internal object NxmRecoveryPolicy {
    const val LIMIT = 64
    enum class Phase { WAITING, DISPATCHING, REAUTH_REQUIRED, REFUSED, RECORDED, VERIFY_REQUIRED }
    data class Row(val id: String, val modId: String, val fileId: String, val phase: Phase)
    private val positiveId = Regex("[1-9][0-9]{0,11}")
    fun valid(row: Row): Boolean =
        positiveId.matches(row.modId) && positiveId.matches(row.fileId) &&
            runCatching { UUID.fromString(row.id).toString() == row.id }.getOrDefault(false)

    fun validRows(rows: List<Row>): Boolean = rows.size <= LIMIT &&
        rows.all(::valid) && rows.map { it.id }.distinct().size == rows.size &&
        rows.map { it.modId to it.fileId }.distinct().size == rows.size

    fun begin(rows: List<Row>, row: Row): List<Row>? {
        if (!validRows(rows) || !valid(row) || row.phase != Phase.WAITING ||
            rows.any { it.id == row.id }) return null
        val previous = rows.singleOrNull { it.modId == row.modId && it.fileId == row.fileId }
        if (previous != null && previous.phase in setOf(Phase.WAITING, Phase.DISPATCHING, Phase.VERIFY_REQUIRED)) return null
        val remaining = rows.filterNot { it == previous }
        val next = listOf(row) + remaining
        if (next.size <= LIMIT) return next
        val evict = next.indexOfLast { it.phase == Phase.RECORDED }
        return if (evict < 0) null else next.filterIndexed { index, _ -> index != evict }
    }

    fun exactReceipt(row: Row, native: List<ModDownloadRecord>): ModDownloadRecord? =
        native.singleOrNull { it.id == row.id }?.takeIf {
            it.source == "nexus" && it.modId == row.modId && it.fileId == row.fileId
        }

    fun reconcile(rows: List<Row>, native: List<ModDownloadRecord>): List<Row> = rows.map { row ->
        when (row.phase) {
            Phase.WAITING -> row.copy(phase = Phase.REAUTH_REQUIRED)
            Phase.DISPATCHING -> row.copy(phase = if (exactReceipt(row, native) != null)
                Phase.RECORDED else Phase.VERIFY_REQUIRED)
            else -> row
        }
    }

    fun complete(row: Row, native: List<ModDownloadRecord>, refusedBeforeAllocation: Boolean): Row =
        when (row.phase) {
            Phase.WAITING -> row.copy(phase = Phase.REAUTH_REQUIRED)
            Phase.DISPATCHING -> row.copy(phase = when {
                exactReceipt(row, native) != null -> Phase.RECORDED
                native.any { it.id == row.id } -> Phase.VERIFY_REQUIRED
                refusedBeforeAllocation -> Phase.REFUSED
                else -> Phase.VERIFY_REQUIRED
            })
            else -> row
        }
}
