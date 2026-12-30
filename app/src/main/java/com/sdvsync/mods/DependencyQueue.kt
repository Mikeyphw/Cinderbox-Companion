package com.sdvsync.mods

import com.sdvsync.util.JsonText

import android.content.Context
import com.sdvsync.mods.api.NexusBrowserHandoff
import com.sdvsync.mods.models.ModManifest
import org.json.JSONArray
import org.json.JSONObject

data class DependencyFile(val uniqueId: String, val minimumVersions: List<String>,
                          val modId: String, val fileId: String, val name: String) {
    val exactKey: String get() = "$modId:$fileId"
    val browserUrl: String get() = requireNotNull(NexusBrowserHandoff.createUrl(modId, fileId))

    fun matches(manifests: List<ModManifest>): Boolean {
        val actual = manifests.filter { ModDependencyPlanner.key(it.uniqueID) == ModDependencyPlanner.key(uniqueId) }
            .singleOrNull() ?: return false
        return minimumVersions.all { ModCompatibility.atLeast(actual.version, it) == true }
    }
}

/** Persist only explicit exact-file bindings, never URLs/tokens or an unverified automatic UID mapping. */
class DependencyQueue(private val context: Context) {
    private val prefs = context.getSharedPreferences("dependency-queue-v1", Context.MODE_PRIVATE)
    companion object {
        private val lock = Any()
        private const val ACTIVE = "active"
        private const val PREFIX = "exact:"
        private const val MAX_QUEUE = 32
        private const val MAX_BINDINGS = 512
        private val positive = Regex("[1-9][0-9]{0,11}")
    }

    private fun validate(file: DependencyFile) {
        require(ModDependencyPlanner.acceptableId(file.uniqueId) &&
            file.uniqueId == ModDependencyPlanner.key(file.uniqueId) &&
            file.minimumVersions.size <= 64 &&
            file.minimumVersions.all { it.isNotBlank() && it.length <= 128 && it.none(Char::isISOControl) } &&
            positive.matches(file.modId) && positive.matches(file.fileId) &&
            file.name.isNotBlank() && file.name.length <= 160) { "Invalid dependency file selection" }
    }
    private fun encode(file: DependencyFile) = JSONObject().apply {
        put("uid", file.uniqueId); put("minimums", JSONArray(file.minimumVersions))
        put("mod", file.modId); put("file", file.fileId); put("name", file.name)
    }.toString()
    private fun decode(raw: String): DependencyFile {
        require(raw.length <= 16384) { "Dependency binding exceeds limit" }
        val obj = JSONObject(JsonText.comments(raw))
        val array = obj.getJSONArray("minimums")
        require(array.length() <= 64)
        return DependencyFile(obj.getString("uid"), (0 until array.length()).map { array.getString(it) },
            obj.getString("mod"), obj.getString("file"), obj.getString("name")).also(::validate)
    }

    fun expected(source: String, modId: String, fileId: String): DependencyFile? = synchronized(lock) {
        if (source != "nexus" || !positive.matches(modId) || !positive.matches(fileId)) return@synchronized null
        val exact = "$modId:$fileId"
        prefs.getString(PREFIX + exact, null)?.let(::decode)?.also {
            check(it.exactKey == exact) { "Dependency file identity changed" }
        }
    }

    // Exact bindings must always be verified, including automatic installation.
    fun requiresReview(source: String, modId: String, fileId: String): Boolean = synchronized(lock) {
        source == "nexus" && positive.matches(modId) && positive.matches(fileId) &&
            prefs.contains(PREFIX + "$modId:$fileId")
    }

    internal fun <T> withExactBinding(source: String, modId: String, fileId: String,
        action: (DependencyFile?, List<DependencyFile>) -> T): T = synchronized(lock) {
        val bound = expected(source, modId, fileId)
        val previous = if (bound == null) emptyList() else active().let { queue ->
            val index = queue.indexOfFirst { it.exactKey == bound.exactKey }
            if (index < 0) emptyList() else queue.take(index)
        }
        action(bound, previous)
    }

    fun active(): List<DependencyFile> = synchronized(lock) {
        val raw = prefs.getString(ACTIVE, "[]") ?: "[]"
        require(raw.length <= 4096)
        val list = JSONArray(JsonText.comments(raw))
        require(list.length() <= MAX_QUEUE)
        (0 until list.length()).map { index ->
            val pair = list.getString(index).split(':')
            require(pair.size == 2)
            requireNotNull(expected("nexus", pair[0], pair[1])) { "Missing dependency file binding" }
        }.also { require(it.map(DependencyFile::exactKey).distinct().size == it.size) }
    }

    /** Replace only the operator queue; retain exact-file guards for already handed-off/in-flight files. */
    fun save(files: List<DependencyFile>) = synchronized(lock) {
        require(files.isNotEmpty() && files.size <= MAX_QUEUE)
        require(files.map { it.uniqueId }.distinct().size == files.size &&
            files.map { it.exactKey }.distinct().size == files.size) { "Choose one exact file per dependency" }
        files.forEach(::validate)
        val added = files.count { !prefs.contains(PREFIX + it.exactKey) }
        require(prefs.all.keys.count { it.startsWith(PREFIX) } + added <= MAX_BINDINGS) {
            "Dependency binding limit reached; existing archive guards have been retained"
        }
        ModDownloadJournal(context).withDependencyBinding { protected ->
            val edit = prefs.edit()
            for (file in files) {
                val prior = expected("nexus", file.modId, file.fileId)
                require(prior == null || prior.uniqueId == file.uniqueId) {
                    "This exact file was already bound to another UniqueID"
                }
                val bound = file.copy(minimumVersions = (file.minimumVersions + prior?.minimumVersions.orEmpty()).distinct().sorted())
                validate(bound)
                if (prior == null || prior.minimumVersions != bound.minimumVersions) {
                    check(protected.none { it.source == "nexus" && it.modId == file.modId && it.fileId == file.fileId }) {
                        "Finish the existing transfer or archive review before binding this exact file"
                    }
                }
                edit.putString(PREFIX + file.exactKey, encode(bound))
            }
            edit.putString(ACTIVE, JSONArray(files.map { it.exactKey }).toString())
            check(edit.commit()) { "Cannot persist dependency queue" }
        }
    }

    fun clear() = synchronized(lock) {
        check(prefs.edit().remove(ACTIVE).commit()) { "Cannot clear dependency queue" }
    }
}
