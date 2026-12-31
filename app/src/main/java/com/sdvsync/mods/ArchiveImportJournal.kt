package com.sdvsync.mods

import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** One durable, explicit SAF import plan. No download credentials or install authority. */
internal class ArchiveImportJournal(private val context: Context) {
    data class Plan(val id: String, val uris: List<String>, val folder: Boolean,
                    val cursor: Int = 0, val parts: List<String> = emptyList(), val part: Int = 0,
                    val inFlight: Boolean = false, val staged: Int = 0) {
        val jobId get() = "$id-$cursor-$part"
    }
    private val prefs = context.getSharedPreferences("archive-import-v1", Context.MODE_PRIVATE)
    companion object {
        private val lock = Any()
        val revision = MutableStateFlow(0L)
    }
    fun read(): Plan? = synchronized(lock) {
        val raw = prefs.getString("plan", null) ?: return@synchronized null
        require(raw.length <= 128 * 1024)
        val o = JSONObject(raw)
        val u = o.getJSONArray("uris")
        val p = o.getJSONArray("parts")
        Plan(o.getString("id"), (0 until u.length()).map { u.getString(it) }, o.getBoolean("folder"),
            o.getInt("cursor"), (0 until p.length()).map { p.getString(it) }, o.getInt("part"),
            o.getBoolean("inFlight"), o.getInt("staged")).also(::validate)
    }
    private fun validate(p: Plan) {
        require(UUID.fromString(p.id).toString() == p.id && p.uris.size in 1..24 &&
            p.uris.all { it.length <= 4096 && Uri.parse(it).scheme == "content" } &&
            (!p.folder || p.uris.size == 1) && p.cursor in 0..p.uris.size &&
            p.parts.size <= 24 && p.parts.distinct().size == p.parts.size &&
            p.parts.all { it.matches(Regex("(input|normalized-[1-9][0-9]?)\\.(zip|7z|rar)")) } &&
            p.part in 0..p.parts.size && (!p.inFlight || p.part < p.parts.size) &&
            p.staged in 0..576)
    }
    private fun write(p: Plan?) {
        val e = prefs.edit()
        if (p == null) e.remove("plan") else {
            validate(p)
            e.putString("plan", JSONObject().apply {
                put("id", p.id); put("uris", JSONArray(p.uris)); put("folder", p.folder)
                put("cursor", p.cursor); put("parts", JSONArray(p.parts)); put("part", p.part)
                put("inFlight", p.inFlight); put("staged", p.staged)
            }.toString())
        }
        check(e.commit()) { "Could not checkpoint archive import" }
        revision.value++
    }
    fun create(uris: List<Uri>, folder: Boolean): Plan = synchronized(lock) {
        check(read() == null) { "Resume or discard the existing import first" }
        val plan = Plan(UUID.randomUUID().toString(), uris.map(Uri::toString), folder)
        validate(plan)
        // Persist before using the provider; if it refuses, do not promise restart recovery.
        uris.forEach { uri ->
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        write(plan)
        plan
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
