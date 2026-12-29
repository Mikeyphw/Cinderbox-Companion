package com.sdvsync.mods.api

import com.sdvsync.util.JsonText

import android.content.Context
import com.sdvsync.mods.ModDownloadAdmission
import com.sdvsync.mods.ModDownloadJournal
import com.sdvsync.mods.api.NxmRecoveryPolicy.Phase
import com.sdvsync.mods.api.NxmRecoveryPolicy.Row
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Single process-owned ledger. Writes commit before admission or dispatch. */
internal class NxmRecoveryLedger(context: Context, private val state: MutableStateFlow<Snapshot>) {
    data class Snapshot(val available: Boolean = false, val rows: List<Row> = emptyList())
    private val prefs = context.applicationContext.getSharedPreferences("cbus03_nxm_requests_v1", Context.MODE_PRIVATE)
    private val native = ModDownloadJournal(context.applicationContext)
    private var rows = emptyList<Row>()
    private var available = false

    init {
        runCatching {
            val json = JSONArray(JsonText.comments(checkNotNull(prefs.getString("rows", "[]"))))
            check(json.length() <= NxmRecoveryPolicy.LIMIT)
            rows = (0 until json.length()).map { index ->
                val o = json.getJSONObject(index)
                check(o.keys().asSequence().toSet() == setOf("id", "modId", "fileId", "phase"))
                Row(o.getString("id"), o.getString("modId"), o.getString("fileId"),
                    Phase.valueOf(o.getString("phase")))
            }
            check(NxmRecoveryPolicy.validRows(rows))
            available = true
            persist(NxmRecoveryPolicy.reconcile(rows, native.list()))
        }.onFailure { unavailable() }
    }

    private fun unavailable() {
        available = false
        state.value = Snapshot(false)
    }

    private fun persist(next: List<Row>): Boolean {
        if (!available) return false
        return try {
            check(NxmRecoveryPolicy.validRows(next))
            val json = JSONArray()
            next.forEach { row ->
                json.put(JSONObject().put("id", row.id).put("modId", row.modId)
                    .put("fileId", row.fileId).put("phase", row.phase.name))
            }
            check(prefs.edit().putString("rows", json.toString()).commit())
            rows = next
            state.value = Snapshot(true, rows)
            true
        } catch (_: Exception) {
            unavailable()
            false
        }
    }

    @Synchronized fun begin(modId: String, fileId: String, requestedId: String? = null): Boolean {
        if (!available) return false
        val row = Row(requestedId ?: UUID.randomUUID().toString(), modId, fileId, Phase.WAITING)
        val next = NxmRecoveryPolicy.begin(rows, row) ?: return false
        return persist(next)
    }

    @Synchronized fun prepareDispatch(modId: String, fileId: String): String? {
        val row = rows.singleOrNull { it.modId == modId && it.fileId == fileId &&
            it.phase == Phase.WAITING } ?: return null
        return row.id.takeIf { persist(rows.map { if (it == row) row.copy(phase = Phase.DISPATCHING) else it }) }
    }

    @Synchronized fun complete(modId: String, fileId: String, admission: ModDownloadAdmission?) {
        if (!available) return
        val row = rows.singleOrNull { it.modId == modId && it.fileId == fileId } ?: return
        // Only these explicit refusals can be known not to allocate a native job.
        val refused = admission != null && admission.reason in setOf("STORAGE_UNAVAILABLE", "INVALID_IDENTITY",
            "ALREADY_ACTIVE", "PAUSED", "VERIFY_REQUIRED", "REVIEW_PENDING", "QUEUE_FULL", "AUTH_EXPIRED")
        val next = runCatching { NxmRecoveryPolicy.complete(row, native.list(), refused) }
            .getOrElse { row.copy(phase = Phase.VERIFY_REQUIRED) }
        persist(rows.map { if (it == row) next else it })
    }

    @Synchronized fun dismiss(id: String): Boolean {
        val row = rows.singleOrNull { it.id == id } ?: return false
        if (row.phase in setOf(Phase.WAITING, Phase.DISPATCHING)) return false
        return persist(rows.filterNot { it.id == id })
    }
}
