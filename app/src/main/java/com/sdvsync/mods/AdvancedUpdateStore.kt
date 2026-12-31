package com.sdvsync.mods

import com.sdvsync.util.JsonText

import android.content.Context
import com.sdvsync.mods.api.NexusBrowserHandoff
import com.sdvsync.mods.models.InstalledMod
import org.json.JSONArray
import org.json.JSONObject

/** Operator plans and pins are local. Exact bindings survive queue clearing and process death. */
class AdvancedUpdateStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("advanced-updates-v1", Context.MODE_PRIVATE)
    companion object {
        private val lock = Any()
        private val positive = Regex("[1-9][0-9]{0,11}")
        private const val PREFIX = "file:"
        private const val PIN = "pin:"
        private const val QUEUE = "queue"
    }
    fun pins(): Map<String, String> = synchronized(lock) {
        prefs.all.filterKeys { it.startsWith(PIN) }.mapKeys { it.key.removePrefix(PIN) }
            .mapValues { it.value as String }
    }
    fun pin(id: String, version: String?) = synchronized(lock) {
        require(ModUpdatePolicy.normalizedId(id) == id)
        val edit = prefs.edit()
        if (version == null) edit.remove(PIN + id) else edit.putString(PIN + id, ModUpdatePolicy.checkedCandidateVersion(version))
        check(edit.commit()) { "Cannot save pin" }
    }
    private fun validate(file: UpdateFileSelection) {
        require(ModUpdatePolicy.normalizedId(file.uniqueId) == file.uniqueId &&
            positive.matches(file.modId) && positive.matches(file.fileId) &&
            ModTreePaths.valid(file.folder) && file.name.isNotBlank() && file.name.length <= 160)
        ModUpdatePolicy.checkedCandidateVersion(file.installedVersion)
        ModUpdatePolicy.checkedCandidateVersion(file.targetVersion)
    }
    private fun encode(file: UpdateFileSelection) = JSONObject().apply {
        put("id", file.uniqueId); put("from", file.installedVersion); put("to", file.targetVersion)
        put("folder", file.folder); put("mod", file.modId); put("file", file.fileId); put("name", file.name)
    }.toString()
    private fun decode(raw: String): UpdateFileSelection {
        require(raw.length <= 8192)
        val o = JSONObject(JsonText.comments(raw))
        return UpdateFileSelection(o.getString("id"), o.getString("from"), o.getString("to"),
            o.getString("folder"), o.getString("mod"), o.getString("file"), o.getString("name")).also(::validate)
    }
    fun requiresReview(source: String, mod: String, file: String): Boolean = synchronized(lock) {
        source == "nexus" && prefs.contains(PREFIX + "$mod:$file")
    }
    fun expected(source: String, mod: String, file: String): UpdateFileSelection? = synchronized(lock) {
        if (source != "nexus") null else prefs.getString(PREFIX + "$mod:$file", null)?.let(::decode)?.also {
            check(it.exactKey == "$mod:$file")
        }
    }
    fun active(): List<UpdateFileSelection> = synchronized(lock) {
        val raw = prefs.getString(QUEUE, "[]") ?: "[]"
        require(raw.length <= 4096)
        val array = JSONArray(JsonText.comments(raw))
        require(array.length() <= 32)
        (0 until array.length()).map { index ->
            val pair = array.getString(index).split(':')
            require(pair.size == 2)
            requireNotNull(expected("nexus", pair[0], pair[1]))
        }.also { require(it.map { f -> f.exactKey }.distinct().size == it.size) }
    }
    fun save(mods: List<InstalledMod>, files: List<UpdateFileSelection>) = synchronized(lock) {
        require(files.size in 1..32) { "Select 1–32 exact files" }
        files.forEach { validate(it); AdvancedUpdatePolicy.validateSource(mods, it, pins()) }
        val ordered = AdvancedUpdatePolicy.order(mods, files)
        require(prefs.all.keys.count { it.startsWith(PREFIX) } +
            files.count { !prefs.contains(PREFIX + it.exactKey) } <= 512) { "Exact file binding limit reached" }
        ModDownloadJournal(context).withDependencyBinding { protected ->
            val edit = prefs.edit()
            for (file in ordered) {
                val old = expected("nexus", file.modId, file.fileId)
                check(old == null || (old.uniqueId == file.uniqueId && old.targetVersion == file.targetVersion)) {
                    "Exact file already bound to another manifest identity or version"
                }
                if (old != file) check(protected.none { it.source == "nexus" && it.modId == file.modId && it.fileId == file.fileId }) {
                    "Finish existing transfer or review before binding this file"
                }
                edit.putString(PREFIX + file.exactKey, encode(file))
            }
            edit.putString(QUEUE, JSONArray(ordered.map { it.exactKey }).toString())
            check(edit.commit()) { "Cannot save update queue" }
        }
    }
    fun clear() = synchronized(lock) { check(prefs.edit().remove(QUEUE).commit()) }
    fun nextUrl(mods: List<InstalledMod>, file: UpdateFileSelection): String = synchronized(lock) {
        check(active().firstOrNull { !AdvancedUpdatePolicy.completed(mods, it) } == file) { "Finish earlier queue entries first" }
        AdvancedUpdatePolicy.validateSource(mods, file, pins())
        requireNotNull(NexusBrowserHandoff.createUrl(file.modId, file.fileId))
    }
    /** Hold the same pin/binding lock from policy classification through exact verification and commit. */
    internal fun <T> withRequestedBinding(source: String, mod: String, file: String,
        mods: List<InstalledMod>, action: (Boolean, Boolean, Map<String, String>) -> T): T = synchronized(lock) {
        val bound = expected(source, mod, file)
        val queue = if (bound == null) emptyList() else active()
        val waiting = bound != null && !AdvancedUpdatePolicy.completed(mods, bound) && queue.any { it.exactKey == bound.exactKey } &&
            queue.firstOrNull { !AdvancedUpdatePolicy.completed(mods, it) } != bound
        action(bound != null, waiting, pins())
    }

    fun <T> withVerified(mods: List<InstalledMod>, source: String, mod: String, file: String,
                         preview: ModArchivePreview, action: () -> T): T = synchronized(lock) {
        verify(mods, source, mod, file, preview)
        action()
    }
    fun verify(mods: List<InstalledMod>, source: String, mod: String, file: String, preview: ModArchivePreview) = synchronized(lock) {
        val bound = expected(source, mod, file) ?: return@synchronized
        AdvancedUpdatePolicy.validateSource(mods, bound, pins())
        val queue = active()
        if (queue.any { it.exactKey == bound.exactKey }) {
            check(queue.firstOrNull { !AdvancedUpdatePolicy.completed(mods, it) } == bound) { "Finish earlier update queue entries first" }
        }
        val installed = mods.groupBy { AdvancedUpdatePolicy.key(it.manifest.uniqueID) }
        val changes = preview.changes.groupBy { AdvancedUpdatePolicy.key(it.uniqueId) }
        val identities = preview.manifests.map { AdvancedUpdatePolicy.key(it.uniqueID) }.toSet()
        check(changes.keys == identities && changes.values.all { it.size == 1 } &&
            changes.all { (id, rows) ->
                val change = rows.single()
                change.action != "ADD" && change.folder == installed[id]?.singleOrNull()?.folderName
            }) { "Update destination changed" }
        AdvancedUpdatePolicy.verify(mods, bound, preview.manifests, pins())
    }
}
