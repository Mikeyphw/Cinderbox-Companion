package com.sdvsync.mods

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** One durable, explicit local or browser import plan. No download credentials or install authority. */
internal class ArchiveImportJournal(private val context: Context) {
    data class Plan(val id: String, val uris: List<String>, val folder: Boolean,
                    val cursor: Int = 0, val parts: List<String> = emptyList(), val part: Int = 0,
                    val inFlight: Boolean = false, val staged: Int = 0,
                    val shared: Boolean = false, val payloads: Set<String> = emptySet(), val duplicates: Int = 0) {
        val jobId get() = "$id-$cursor-$part"
    }
    private val prefs = context.getSharedPreferences("archive-import-v1", Context.MODE_PRIVATE)
    companion object {
        private val lock = Any()
        val revision = MutableStateFlow(0L)
    }
    fun read(): Plan? = synchronized(lock) {
        val raw = prefs.getString("plan", null) ?: return@synchronized null
        require(raw.length <= 512 * 1024)
        val o = JSONObject(raw)
        val u = o.getJSONArray("uris")
        val p = o.getJSONArray("parts")
        Plan(o.getString("id"), (0 until u.length()).map { u.getString(it) }, o.getBoolean("folder"),
            o.getInt("cursor"), (0 until p.length()).map { p.getString(it) }, o.getInt("part"),
            o.getBoolean("inFlight"), o.getInt("staged"), o.optBoolean("shared"),
            o.optJSONArray("payloads")?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() }.orEmpty(),
            o.optInt("duplicates")).also(::validate)
    }
    private fun validate(p: Plan) {
        require(UUID.fromString(p.id).toString() == p.id && p.uris.size in 1..24 &&
            p.uris.all { it.length <= 4096 && Uri.parse(it).scheme == "content" } &&
            (!p.folder || p.uris.size == 1) && p.cursor in 0..p.uris.size &&
            p.parts.size <= 24 && p.parts.distinct().size == p.parts.size &&
            p.parts.all { it.matches(Regex("(input|normalized-[1-9][0-9]?)\\.(zip|7z|rar)")) } &&
            p.part in 0..p.parts.size && (!p.inFlight || p.part < p.parts.size) &&
            p.staged in 0..576 && p.duplicates in 0..1_728_000 &&
            p.payloads.size <= 5000 && p.payloads.all { it.matches(Regex("[a-f0-9]{64}")) })
    }
    private fun write(p: Plan?) {
        val e = prefs.edit()
        if (p == null) e.remove("plan").remove("paused").remove("unavailable_plan").remove("unavailable_index").remove("waiting_queue") else {
            validate(p)
            e.putString("plan", JSONObject().apply {
                put("id", p.id); put("uris", JSONArray(p.uris)); put("folder", p.folder)
                put("cursor", p.cursor); put("parts", JSONArray(p.parts)); put("part", p.part)
                put("inFlight", p.inFlight); put("staged", p.staged)
                put("shared", p.shared); put("payloads", JSONArray(p.payloads.toList().sorted()))
                put("duplicates", p.duplicates)
            }.toString())
        }
        check(e.commit()) { "Could not checkpoint archive import" }
        revision.value++
    }
    /** Existing paused imports may receive additional document selections. Never reset a cursor. */
    fun create(uris: List<Uri>, folder: Boolean, shared: Boolean = false): Plan = synchronized(lock) {
        val previous = read()
        val incoming = uris.map(Uri::toString).distinct()
        require(incoming.isNotEmpty())
        check(previous == null || (!previous.folder && !folder) ||
            (previous.folder == folder && previous.uris == incoming)) { "Resume or discard the existing folder import first" }
        val candidate = previous?.copy(uris = (previous.uris + incoming).distinct(), shared = previous.shared || shared)
            ?: Plan(UUID.randomUUID().toString(), incoming, folder, shared = shared)
        validate(candidate)
        // Never ask for a second grant. Some valid document providers only offer temporary
        // reads; copy those inputs immediately rather than rejecting the selection.
        var transient = shared
        uris.forEach { uri ->
            if (runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }.isFailure) transient = true
        }
        val plan = candidate.copy(shared = candidate.shared || transient)
        write(plan)
        setPaused(false)
        plan
    }
    fun source(p: Plan, index: Int): File {
        require(index in p.uris.indices)
        return File(work(p), "source-$index.zip")
    }
    fun normalization(p: Plan): File = File(work(p), "normalize")
    fun firstUncopied(p: Plan): Int? = (p.cursor until p.uris.size).firstOrNull {
        // A v1 plan can already have normalized parts without a private source.
        !(it == p.cursor && p.parts.isNotEmpty()) && !source(p, it).isFile
    }
    fun waitingForQueue(): Boolean = synchronized(lock) { prefs.getBoolean("waiting_queue", false) }
    fun setWaitingForQueue(value: Boolean) = synchronized(lock) {
        check(prefs.edit().putBoolean("waiting_queue", value).commit())
        revision.value++
    }
    fun isPaused(): Boolean = synchronized(lock) { prefs.getBoolean("paused", false) }
    fun setPaused(value: Boolean) = synchronized(lock) {
        check(prefs.edit().putBoolean("paused", value).commit())
        revision.value++
    }
    fun unavailableSource(): Int? = synchronized(lock) {
        val p = read() ?: return@synchronized null
        val index = prefs.getInt("unavailable_index", -1)
        index.takeIf { prefs.getString("unavailable_plan", null) == p.id &&
            it in p.cursor until p.uris.size && !source(p, it).isFile }
    }
    fun markUnavailable(p: Plan, index: Int) = synchronized(lock) {
        check(read()?.id == p.id)
        check(prefs.edit().putString("unavailable_plan", p.id).putInt("unavailable_index", index).commit())
        revision.value++
    }
    fun reselect(index: Int, uri: Uri): Plan = synchronized(lock) {
        val plan = requireNotNull(read())
        check(!plan.folder && index == unavailableSource()) { "Import source changed; reopen Downloads" }
        require(uri.scheme == "content")
        val transient = runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.isFailure
        checkpoint(plan, plan.copy(shared = plan.shared || transient,
            uris = plan.uris.toMutableList().apply { set(index, uri.toString()) }))
    }
    fun skipCurrent(): Plan = synchronized(lock) {
        val p = requireNotNull(read())
        check(p.cursor < p.uris.size && p.parts.isEmpty() && !p.inFlight) { "Source is already being reviewed" }
        val next = checkpoint(p, p.copy(cursor = p.cursor + 1))
        source(p, p.cursor).delete()
        normalization(p).deleteRecursively()
        next
    }
    fun skippableSource(): Int? = synchronized(lock) {
        read()?.let { p -> p.cursor.takeIf { it < p.uris.size && p.parts.isEmpty() && !p.inFlight } }
    }
    fun checkpoint(before: Plan, after: Plan): Plan = synchronized(lock) {
        check(read() == before && after.id == before.id) { "Import checkpoint changed" }
        write(after); after
    }
    fun work(p: Plan): File = File(context.noBackupFilesDir, "archive-import-${p.id}")
    fun clear(p: Plan) = synchronized(lock) {
        check(read() == p) { "Import checkpoint changed" }
        write(null)
        // URI grants may be shared with other app workflows. Do not revoke them blindly.
        work(p).deleteRecursively()
    }
}
