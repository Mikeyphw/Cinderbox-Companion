package com.sdvsync.mods

import com.sdvsync.util.JsonText

import android.content.Context
import com.sdvsync.mods.api.NexusBrowserHandoff
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.InstallResult
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/** Operator plans and pins are local. Exact bindings survive queue clearing and process death. */
class AdvancedUpdateStore(private val context: Context, preferencesName: String = "advanced-updates-v1") {
    private val prefs = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    companion object {
        private val lock = Any()
        private val positive = Regex("[1-9][0-9]{0,11}")
        private const val PREFIX = "file:"
        private const val PIN = "pin:"
        private const val QUEUE = "queue"
        private const val SCOPE = "scope:"
        private const val RECEIPT = "committed:"
        private val digest = Regex("[0-9a-f]{64}")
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
    private fun checkScope(file: UpdateFileSelection, storageBinding: String, allowLegacyReview: Boolean = false) {
        val stored = prefs.getString(SCOPE + file.exactKey, null)
        check(digest.matches(storageBinding) && (stored == storageBinding || (stored == null && allowLegacyReview))) {
            "Update was planned for another or unverified Mods storage; rebuild the queue"
        }
    }

    /** This is a receipt for our own committed transaction, not publisher authentication
     * or a claim that installed assets have not subsequently changed. */
    fun completed(mods: List<InstalledMod>, file: UpdateFileSelection, storageBinding: String?): Boolean = synchronized(lock) {
        if (storageBinding == null || !AdvancedUpdatePolicy.targetPresent(mods, file)) return@synchronized false
        if (prefs.getString(SCOPE + file.exactKey, null) != storageBinding) return@synchronized false
        val raw = prefs.getString(RECEIPT + file.exactKey, null) ?: return@synchronized false
        runCatching {
            val record = JSONObject(raw)
            record.getString("scope") == storageBinding && record.getString("selection") == encode(file) &&
                digest.matches(record.getString("archive")) &&
                AdvancedUpdatePolicy.sameLogicalFolder(record.getString("folder"), file.folder)
        }.getOrDefault(false)
    }

    fun save(mods: List<InstalledMod>, files: List<UpdateFileSelection>, storageBinding: String) = synchronized(lock) {
        require(digest.matches(storageBinding)) { "Mods storage has not been verified" }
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
                val oldScope = prefs.getString(SCOPE + file.exactKey, null)
                if (old != file || oldScope != storageBinding) check(protected.none { it.source == "nexus" && it.modId == file.modId && it.fileId == file.fileId }) {
                    "Finish existing transfer or review before binding this file"
                }
                edit.putString(PREFIX + file.exactKey, encode(file))
                edit.putString(SCOPE + file.exactKey, storageBinding)
                // A newly planned source is not the previous installed postimage.
                edit.remove(RECEIPT + file.exactKey)
            }
            edit.putString(QUEUE, JSONArray(ordered.map { it.exactKey }).toString())
            check(edit.commit()) { "Cannot save update queue" }
        }
    }
    fun clear() = synchronized(lock) { check(prefs.edit().remove(QUEUE).commit()) }
    fun nextUrl(mods: List<InstalledMod>, file: UpdateFileSelection, storageBinding: String): String = synchronized(lock) {
        checkScope(file, storageBinding)
        check(active().firstOrNull { !completed(mods, it, storageBinding) } == file) { "Finish earlier queue entries first" }
        AdvancedUpdatePolicy.validateSource(mods, file, pins())
        requireNotNull(NexusBrowserHandoff.createUrl(file.modId, file.fileId))
    }
    internal fun validateDispatch(mods: List<InstalledMod>, file: UpdateFileSelection, storageBinding: String) = synchronized(lock) {
        checkScope(file, storageBinding)
        check(expected("nexus", file.modId, file.fileId) == file) { "Exact file binding changed" }
        AdvancedUpdatePolicy.validateSource(mods, file, pins())
    }

    /** Hold the same pin/binding lock from policy classification through exact verification and commit. */
    internal fun <T> withRequestedBinding(source: String, mod: String, file: String,
        mods: List<InstalledMod>, storageBinding: String, action: (Boolean, Boolean, Map<String, String>) -> T): T = synchronized(lock) {
        val bound = expected(source, mod, file)
        if (bound != null) checkScope(bound, storageBinding)
        val queue = if (bound == null) emptyList() else active()
        val waiting = bound != null && !completed(mods, bound, storageBinding) && queue.any { it.exactKey == bound.exactKey } &&
            queue.firstOrNull { !completed(mods, it, storageBinding) } != bound
        action(bound != null, waiting, pins())
    }

    fun withVerified(mods: List<InstalledMod>, source: String, mod: String, file: String,
                         preview: ModArchivePreview, action: () -> InstallResult): InstallResult = synchronized(lock) {
        verify(mods, source, mod, file, preview)
        // Old plans lacked storage identity. Only a newly approved archive review
        // may bind an existing legacy selection, never automatic install or dispatch.
        expected(source, mod, file)?.let { bound ->
            if (!prefs.contains(SCOPE + bound.exactKey)) {
                check(prefs.edit().putString(SCOPE + bound.exactKey, preview.storageBinding).commit())
            }
        }
        action().also { if (it is InstallResult.Success) recordCommitted(source, mod, file, preview, it.mods) }
    }

    /** Called only after durable installation success. If receipt storage fails, preserve
     * the successful install result; the queue refuses to infer completion from version. */
    internal fun recordCommitted(source: String, mod: String, file: String, preview: ModArchivePreview,
                                 installed: List<InstalledMod>) = synchronized(lock) {
        runCatching {
            val bound = expected(source, mod, file) ?: return@synchronized
            checkScope(bound, preview.storageBinding)
            val target = requireNotNull(AdvancedUpdatePolicy.installed(installed, bound))
            check(AdvancedUpdatePolicy.targetPresent(installed, bound) && digest.matches(preview.sha256))
            check(preview.changes.single { AdvancedUpdatePolicy.key(it.uniqueId) == bound.uniqueId }.folder == target.folderName)
            val receipt = JSONObject().put("scope", preview.storageBinding).put("selection", encode(bound))
                .put("archive", preview.sha256).put("folder", target.folderName)
            check(prefs.edit().putString(RECEIPT + bound.exactKey, receipt.toString()).commit())
        }.onFailure { Log.e("AdvancedUpdateStore", "Committed update receipt unavailable; queue remains unverified", it) }
        Unit
    }
    fun verify(mods: List<InstalledMod>, source: String, mod: String, file: String, preview: ModArchivePreview) = synchronized(lock) {
        val bound = expected(source, mod, file) ?: return@synchronized
        checkScope(bound, preview.storageBinding, allowLegacyReview = true)
        AdvancedUpdatePolicy.validateSource(mods, bound, pins())
        val queue = active()
        if (queue.any { it.exactKey == bound.exactKey }) {
            check(queue.firstOrNull { !completed(mods, it, preview.storageBinding) } == bound) { "Finish earlier update queue entries first" }
        }
        val installed = mods.groupBy { AdvancedUpdatePolicy.key(it.manifest.uniqueID) }
        val changes = preview.changes.groupBy { AdvancedUpdatePolicy.key(it.uniqueId) }
        val identities = preview.manifests.map { AdvancedUpdatePolicy.key(it.uniqueID) }.toSet()
        check(changes.keys == identities && changes.values.all { it.size == 1 } &&
            changes.all { (id, rows) ->
                val change = rows.single()
                change.action in setOf("REPLACE", "MERGE") && change.folder == installed[id]?.singleOrNull()?.folderName
            }) { "Update destination changed" }
        AdvancedUpdatePolicy.verify(mods, bound, preview.manifests, pins(),
            queue.filter { it.exactKey != bound.exactKey }.map { it.uniqueId }.toSet())
    }
}
