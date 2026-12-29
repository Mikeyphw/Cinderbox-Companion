package com.sdvsync.console

import com.sdvsync.util.JsonText

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Local private history only. At most 12 snapshots, each capped before encoding. */
internal class ConsoleHistory(private val directory: File) {
    companion object {
        const val LIMIT = 12
        const val MAX_FILE_BYTES = 2 * 1024 * 1024
        private val safeId = Regex("[0-9a-f-]{36}")
    }
    private fun sessionFile(id: String): File {
        require(safeId.matches(id)); return File(directory, "$id.json")
    }
    fun load(): List<ConsoleSession> {
        if (!directory.exists()) return emptyList()
        val files = directory.listFiles() ?: error("History unavailable")
        return files.filter { it.name.removeSuffix(".json").let(safeId::matches) && it.name.endsWith(".json") }
            .sortedByDescending { it.lastModified() }.take(LIMIT).mapNotNull { file ->
                runCatching {
                    val raw = AtomicFile(file).openRead().use { input ->
                        val bytes = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            require(n > 0 && bytes.size() + n <= MAX_FILE_BYTES)
                            bytes.write(buf, 0, n)
                        }
                        bytes.toString("UTF-8")
                    }
                    val json = JSONObject(JsonText.comments(raw))
                    val id = json.getString("id")
                    require(file == sessionFile(id))
                    val lines = json.getJSONArray("lines")
                    require(lines.length() <= ConsoleSessionTracker.MAX_LINES)
                    ConsoleSession(id, json.getString("source").take(128),
                        json.getLong("start"), json.getLong("updated"),
                        ConsoleSessionTracker.retain((0 until lines.length()).map { lines.getString(it) }),
                        json.optInt("gaps").coerceAtLeast(0),
                        json.optString("ended").ifBlank { "Previous observation ended" }.take(128), json.optBoolean("trimmed"))
                }.getOrNull()
            }.sortedByDescending { it.updatedAt }
    }

    fun save(session: ConsoleSession) {
        check(directory.mkdirs() || directory.isDirectory)
        val payload = JSONObject().put("id", session.id).put("source", session.source)
            .put("start", session.startedAt).put("updated", session.updatedAt)
            .put("gaps", session.gaps).put("ended", session.ended ?: "").put("trimmed", session.trimmed)
            .put("lines", JSONArray(ConsoleSessionTracker.retain(session.lines))).toString().toByteArray(Charsets.UTF_8)
        require(payload.size <= MAX_FILE_BYTES)
        val atomic = AtomicFile(sessionFile(session.id))
        val stream = atomic.startWrite()
        try { stream.write(payload); atomic.finishWrite(stream) }
        catch (error: Exception) { atomic.failWrite(stream); throw error }
        val files = directory.listFiles() ?: error("History unavailable")
        files.filter { it.name.endsWith(".json") && safeId.matches(it.name.removeSuffix(".json")) && it != sessionFile(session.id) }
            .sortedByDescending { it.lastModified() }.drop(LIMIT - 1).forEach { AtomicFile(it).delete() }
    }

    fun clearExcept(id: String?) {
        if (!directory.exists()) return
        (directory.listFiles() ?: error("History unavailable")).forEach {
            val name = it.name.removeSuffix(".bak").removeSuffix(".new").removeSuffix(".json")
            if (safeId.matches(name) && name != id) AtomicFile(sessionFile(name)).delete()
        }
        check(directory.listFiles()?.none {
            val name = it.name.removeSuffix(".bak").removeSuffix(".new").removeSuffix(".json")
            safeId.matches(name) && name != id
        } == true)
    }
}
