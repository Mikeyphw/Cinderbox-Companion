package com.sdvsync.mods

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModManifest
import java.util.Locale
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/** Cache identity is distinct from a write authorization. Never share records between
 * different installations, roots, observed root identities or storage providers. */
internal data class InventoryBinding(val installation: String, val root: String, val rootKey: String,
                                     val provider: String, val preference: String) {
    val key: String get() = java.security.MessageDigest.getInstance("SHA-256").digest(
        listOf(installation, root, rootKey, provider, preference).joinToString("\u0000").toByteArray(Charsets.UTF_8)
    ).joinToString("") { "%02x".format(it) }
}

internal data class InventoryEvidence(val manifestKey: String, val manifestTime: String, val size: Long,
                                      val directoryKey: String, val directoryTime: String) {
    val reusable: Boolean get() = manifestKey.isNotBlank() && directoryKey.isNotBlank()
}
internal data class InventoryRecord(val mod: InstalledMod, val evidence: InventoryEvidence? = null)
internal data class InventoryImage(val binding: InventoryBinding, val records: List<InventoryRecord>, val generation: Long = 0,
    val categories: Set<String> = InventoryIndexPolicy.parentCategories(records.map { it.mod.folderName })) {
    val mods get() = records.map { it.mod }
}

/** Pure stable-identity/delta policy. Known renames take precedence over path matches.
 * A duplicate UniqueID alone never proves that two physical instances are the same. */
internal object InventoryIndexPolicy {
    fun reconcile(previous: InventoryImage?, binding: InventoryBinding, observed: List<InventoryRecord>,
                  renames: Map<String, String> = emptyMap(),
                  categories: Set<String>? = null): InventoryImage {
        val old = previous?.takeIf { it.binding == binding }?.records.orEmpty()
        val byPath = old.associateBy { it.mod.folderName }
        val byDirectory = old.filter { !it.evidence?.directoryKey.isNullOrBlank() }
            .groupBy { it.evidence!!.directoryKey }
        val reverse = renames.entries.associate { it.value to it.key }
        val observedKeys = observed.filter { !it.evidence?.directoryKey.isNullOrBlank() }
            .groupingBy { it.evidence!!.directoryKey }.eachCount()
        val observedPaths = observed.map { it.mod.folderName }.toSet()
        val used = hashSetOf<String>()
        require(observed.size <= ModTreePaths.MAX_MOD_FOLDERS && ModTreePaths.disjoint(observed.map { it.mod.folderName }))
        val result = observed.map { record ->
            val mod = record.mod
            require(ModTreePaths.valid(mod.folderName))
            val id = AdvancedLoadoutPolicy.key(mod.manifest.uniqueID)
            val exact = byPath[mod.folderName]?.takeIf { prior ->
                // A known different directory identity is a replacement, not the same instance.
                val before = prior.evidence?.directoryKey.orEmpty()
                val after = record.evidence?.directoryKey.orEmpty()
                before.isBlank() || after.isBlank() || before == after
            }
            val relocated = record.evidence?.directoryKey?.takeIf { it.isNotBlank() && observedKeys[it] == 1 }
                ?.let { byDirectory[it]?.singleOrNull() }?.takeIf { it.mod.folderName !in observedPaths }
            val candidates = listOfNotNull(reverse[mod.folderName]?.let(byPath::get), exact, relocated)
            val instance = candidates.firstNotNullOfOrNull { candidate ->
                candidate.mod.localInstanceId?.takeIf { it !in used &&
                    AdvancedLoadoutPolicy.key(candidate.mod.manifest.uniqueID) == id }
            } ?: UUID.randomUUID().toString()
            check(used.add(instance))
            record.copy(mod = mod.copy(localInstanceId = instance))
        }
        val paths = result.map { it.mod.folderName }.toSet()
        val normalizedCategories = validCategories((categories ?: previous?.takeIf { it.binding == binding }?.categories.orEmpty()) +
            parentCategories(paths), paths)
        return InventoryImage(binding, result.sortedWith(compareBy<InventoryRecord> {
            it.mod.manifest.name.lowercase(Locale.ROOT)
        }.thenBy { it.mod.folderName }), previous?.takeIf { it.binding == binding }?.generation ?: 0, normalizedCategories)
    }

    fun parentCategories(paths: Collection<String>): Set<String> = buildSet {
        paths.forEach { path ->
            var parent = path.substringBeforeLast('/', "")
            while (parent.isNotEmpty()) {
                if (!add(parent)) break
                parent = parent.substringBeforeLast('/', "")
            }
        }
    }

    /** A category can never be a manifest boundary or below one. */
    fun validCategories(categories: Set<String>, mods: Set<String>): Set<String> {
        require(categories.size <= 250000)
        val leaves = mods.map { it.lowercase(Locale.ROOT) }.toHashSet()
        return categories.filterTo(linkedSetOf()) { path ->
            if (!ModTreePaths.valid(path)) false else {
                var ancestor = path.lowercase(Locale.ROOT)
                var clear = true
                while (ancestor.isNotEmpty() && clear) {
                    clear = ancestor !in leaves
                    ancestor = ancestor.substringBeforeLast('/', "")
                }
                clear
            }
        }
    }

    /** Exact organization receipts remap category paths (including empty descendants)
     * without rescanning the tree or guessing from enabled names. */
    fun categoryPostimage(categories: Set<String>, moves: List<ProfileFolderMove>): Set<String> {
        val updated = linkedSetOf<String>()
        for (path in categories) {
            val move = moves.firstOrNull { it.from.isNotEmpty() && (path == it.from || path.startsWith("${it.from}/")) }
            if (move == null) updated += path
            else if (move.to.isNotEmpty()) updated += move.to + path.removePrefix(move.from)
        }
        moves.filter { it.from.isEmpty() && it.to.isNotEmpty() }.forEach { updated += it.to }
        return updated
    }

    /** External observation adjusts only changed, uniquely identified installed rows.
     * Missing desired IDs and duplicates remain untouched. Never propagate to other profiles. */
    fun externalMembership(before: List<InstalledMod>, after: List<InstalledMod>, desired: Set<String>): Set<String> {
        val old = before.groupBy { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }
        val current = after.groupBy { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }
        val result = desired.toMutableSet()
        for ((id, copies) in current) {
            if (!AdvancedLoadoutPolicy.validId(id) || copies.size != 1) continue
            val mod = copies.single()
            val previous = old[id].orEmpty()
            if (previous.size > 1) continue
            when {
                previous.isEmpty() && mod.enabled -> result.add(id)
                previous.size == 1 && previous.single().enabled != mod.enabled &&
                    ((id in desired) == previous.single().enabled) -> if (mod.enabled) result.add(id) else result.remove(id)
            }
        }
        return result
    }

}

/** App-private rebuildable SQLite cache. Profiles, journals and authorization are
 * deliberately not owned by this database. Reconciliation commits only changed rows
 * and their edge records atomically; the latest complete scope is published last. */
internal class LocalInventoryIndex(context: Context, name: String = "local-inventory-v1.db") :
    SQLiteOpenHelper(context, java.io.File(context.noBackupFilesDir, name).absolutePath, null, 2) {
    override fun onConfigure(db: SQLiteDatabase) { db.setForeignKeyConstraintsEnabled(true) }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE scopes(scope TEXT PRIMARY KEY, touched INTEGER NOT NULL, manifest_bytes INTEGER NOT NULL, generation INTEGER NOT NULL)")
        db.execSQL("""CREATE TABLE mods(scope TEXT NOT NULL, path TEXT NOT NULL, instance TEXT NOT NULL,
            uid TEXT NOT NULL, name TEXT NOT NULL, author TEXT NOT NULL, version TEXT NOT NULL,
            enabled INTEGER NOT NULL, manifest TEXT NOT NULL, installed_at INTEGER NOT NULL,
            origin TEXT, bytes INTEGER NOT NULL, config INTEGER, manifest_key TEXT, manifest_time TEXT,
            manifest_size INTEGER, directory_key TEXT, directory_time TEXT,
            PRIMARY KEY(scope,path), UNIQUE(scope,instance),
            FOREIGN KEY(scope) REFERENCES scopes(scope) ON DELETE CASCADE)""")
        db.execSQL("CREATE INDEX mods_uid ON mods(scope,uid)")
        db.execSQL("CREATE INDEX mods_name ON mods(scope,name COLLATE NOCASE)")
        db.execSQL("CREATE INDEX mods_enabled ON mods(scope,enabled)")
        db.execSQL("""CREATE TABLE edges(scope TEXT NOT NULL, path TEXT NOT NULL, ordinal INTEGER NOT NULL,
            prerequisite TEXT NOT NULL, minimum TEXT, required INTEGER NOT NULL,
            PRIMARY KEY(scope,path,ordinal), FOREIGN KEY(scope,path) REFERENCES mods(scope,path) ON DELETE CASCADE)""")
        db.execSQL("CREATE INDEX edges_reverse ON edges(scope,prerequisite,required)")
        createCategories(db)
    }
    private fun createCategories(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE categories(scope TEXT NOT NULL, path TEXT NOT NULL, PRIMARY KEY(scope,path), FOREIGN KEY(scope) REFERENCES scopes(scope) ON DELETE CASCADE)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Additive migration retains stable mod instance IDs and scope generations.
        if (oldVersion == 1 && newVersion == 2) createCategories(db)
        else error("Unknown inventory index upgrade")
    }

    @Synchronized fun read(binding: InventoryBinding, parser: ModManifestParser): InventoryImage? {
        val db = readableDatabase
        val generation = db.rawQuery("SELECT generation FROM scopes WHERE scope=?", arrayOf(binding.key)).use {
            if (!it.moveToFirst()) return null
            it.getLong(0).also { value -> require(value > 0) }
        }
        val records = mutableListOf<InventoryRecord>()
        var serializedBytes = 0L
        db.rawQuery("""SELECT path,instance,uid,enabled,manifest,installed_at,origin,bytes,config,
            manifest_key,manifest_time,manifest_size,directory_key,directory_time
            FROM mods WHERE scope=? ORDER BY name COLLATE NOCASE,path""", arrayOf(binding.key)).use { cursor ->
            while (cursor.moveToNext()) {
                check(records.size < ModTreePaths.MAX_MOD_FOLDERS)
                val path = cursor.getString(0)
                require(ModTreePaths.valid(path))
                val instance = cursor.getString(1)
                require(runCatching { UUID.fromString(instance).toString() == instance }.getOrDefault(false))
                val json = cursor.getString(4)
                serializedBytes += json.toByteArray(Charsets.UTF_8).size
                require(json.length <= MAX_SERIALIZED_MANIFEST && serializedBytes <= MAX_INDEX_BYTES)
                val manifest = requireNotNull(parser.parse(json))
                require(AdvancedLoadoutPolicy.key(manifest.uniqueID) == cursor.getString(2))
                val config = if (cursor.isNull(8)) null else cursor.getInt(8) != 0
                val evidence = if (cursor.isNull(9)) null else InventoryEvidence(cursor.getString(9),
                    cursor.getString(10), cursor.getLong(11), cursor.getString(12), cursor.getString(13))
                records += InventoryRecord(InstalledMod(manifest, path, java.io.File(binding.root,path).absolutePath,
                    cursor.getInt(3) != 0, cursor.getLong(5), if (cursor.isNull(6)) null else cursor.getString(6),
                    cursor.getLong(7), config, instance), evidence)
            }
        }
        require(ModTreePaths.disjoint(records.map { it.mod.folderName }))
        val categories = linkedSetOf<String>()
        db.rawQuery("SELECT path FROM categories WHERE scope=?", arrayOf(binding.key)).use { cursor ->
            while (cursor.moveToNext()) {
                require(categories.size < 250000)
                categories += cursor.getString(0).also { require(ModTreePaths.valid(it)) }
            }
        }
        // v1 images have no category rows until the next metadata observation.
        val visibleCategories = InventoryIndexPolicy.validCategories(categories +
            InventoryIndexPolicy.parentCategories(records.map { it.mod.folderName }), records.map { it.mod.folderName }.toSet())
        // The generation must not have changed between the scope and row queries.
        require(db.rawQuery("SELECT generation FROM scopes WHERE scope=?",arrayOf(binding.key)).use {
            it.moveToFirst() && it.getLong(0) == generation
        }) { "Inventory generation changed during read" }
        return InventoryImage(binding, records, generation, visibleCategories)
    }

    data class WriteResult(val changedRows: Int, val generation: Long)

    /** Generation CAS prevents two cache writers silently replacing a newer image. */
    @Synchronized fun write(previous: InventoryImage?, image: InventoryImage, rewrite: Boolean = false): WriteResult {
        val db = writableDatabase
        val binding = image.binding
        val prior = previous?.takeIf { it.binding == binding }
        val old = prior?.takeUnless { rewrite }?.records?.associateBy { it.mod.folderName }.orEmpty()
        val next = image.records.associateBy { it.mod.folderName }
        val removed = old.keys - next.keys
        val changed = next.values.filter { old[it.mod.folderName] != it }
        val scope = binding.key
        db.beginTransaction()
        val generation: Long
        try {
            val actualGeneration = db.rawQuery("SELECT generation FROM scopes WHERE scope=?",arrayOf(scope)).use {
                if (it.moveToFirst()) it.getLong(0) else 0L
            }
            check(actualGeneration == (prior?.generation ?: 0L)) { "Inventory index generation changed; reconcile storage" }
            val rebuild = prior == null || rewrite
            // Query actual stored rows (v1 migration may have derived parent categories).
            val storedCategories = linkedSetOf<String>()
            db.rawQuery("SELECT path FROM categories WHERE scope=?", arrayOf(scope)).use { cursor ->
                while (cursor.moveToNext()) { require(storedCategories.size < 250000); storedCategories += cursor.getString(0) }
            }
            val removedCategories = storedCategories - image.categories
            val addedCategories = image.categories - storedCategories
            generation = if (rebuild || removed.isNotEmpty() || changed.isNotEmpty() || removedCategories.isNotEmpty() || addedCategories.isNotEmpty()) Math.addExact(actualGeneration,1L) else actualGeneration
            val scopeValues = ContentValues().apply {
                put("scope",scope); put("touched",System.currentTimeMillis()); put("manifest_bytes",0L); put("generation",generation)
            }
            db.insertWithOnConflict("scopes",null,scopeValues,SQLiteDatabase.CONFLICT_IGNORE)
            var total = if (rebuild) 0L else db.rawQuery("SELECT manifest_bytes FROM scopes WHERE scope=?",arrayOf(scope)).use {
                check(it.moveToFirst()); it.getLong(0)
            }
            // Unknown prior image means repair/rebuild this cache scope only.
            if (rebuild) db.delete("mods","scope=?",arrayOf(scope))
            else (removed + changed.map { it.mod.folderName }).forEach {
                db.rawQuery("SELECT length(CAST(manifest AS BLOB)) FROM mods WHERE scope=? AND path=?",arrayOf(scope,it)).use { row ->
                    if (row.moveToFirst()) total -= row.getLong(0)
                }
                db.delete("mods","scope=? AND path=?",arrayOf(scope,it))
            }
            changed.forEach { record ->
                val mod = record.mod
                val manifest = encode(mod.manifest)
                total += manifest.toByteArray(Charsets.UTF_8).size
                require(manifest.length <= MAX_SERIALIZED_MANIFEST && total in 0..MAX_INDEX_BYTES)
                val values = ContentValues().apply {
                    put("scope",scope); put("path",mod.folderName); put("instance",requireNotNull(mod.localInstanceId))
                    put("uid",AdvancedLoadoutPolicy.key(mod.manifest.uniqueID)); put("name",mod.manifest.name)
                    put("author",mod.manifest.author); put("version",mod.manifest.version); put("enabled",if (mod.enabled) 1 else 0)
                    put("manifest",manifest); put("installed_at",mod.installedAt); put("origin",mod.installedFrom)
                    put("bytes",mod.fileSize); mod.hasConfig?.let { put("config",if (it) 1 else 0) } ?: putNull("config")
                    record.evidence?.let {
                        put("manifest_key",it.manifestKey); put("manifest_time",it.manifestTime); put("manifest_size",it.size)
                        put("directory_key",it.directoryKey); put("directory_time",it.directoryTime)
                    }
                }
                db.insertOrThrow("mods",null,values)
                ModDependencyPolicy.requirements(mod.manifest).forEachIndexed { ordinal, edge ->
                    db.insertOrThrow("edges",null,ContentValues().apply {
                        put("scope",scope); put("path",mod.folderName); put("ordinal",ordinal)
                        put("prerequisite",AdvancedLoadoutPolicy.key(edge.uniqueID)); put("minimum",edge.minimumVersion)
                        put("required",if (edge.isRequired) 1 else 0)
                    })
                }
            }
            removedCategories.forEach { db.delete("categories","scope=? AND path=?",arrayOf(scope,it)) }
            addedCategories.forEach { path ->
                db.insertOrThrow("categories", null, ContentValues().apply { put("scope",scope); put("path",path) })
            }
            scopeValues.put("manifest_bytes",total)
            db.update("scopes",scopeValues,"scope=?",arrayOf(scope))
            // Bound old provider/root scopes. Only this rebuildable cache is pruned.
            db.execSQL("DELETE FROM scopes WHERE scope IN (SELECT scope FROM scopes WHERE scope<>? ORDER BY touched DESC LIMIT -1 OFFSET 3)", arrayOf(scope))
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return WriteResult(removed.size + changed.size,generation)
    }

    @Synchronized fun forget(binding: InventoryBinding) {
        writableDatabase.delete("scopes","scope=?",arrayOf(binding.key))
    }

    companion object {
        private const val MAX_SERIALIZED_MANIFEST = 1_048_576
        private const val MAX_INDEX_BYTES = 64L * 1024 * 1024
        internal fun encode(m: ModManifest): String = JSONObject().apply {
            put("Name",m.name); put("Author",m.author); put("Version",m.version); put("UniqueID",m.uniqueID)
            put("Description",m.description); put("MinimumApiVersion",m.minimumApiVersion); put("EntryDll",m.entryDll)
            m.contentPackFor?.let { host -> put("ContentPackFor",JSONObject().apply {
                put("UniqueID",host.uniqueID); put("MinimumVersion",host.minimumVersion)
            }) }
            put("Dependencies",JSONArray().apply { m.dependencies.forEach { edge -> put(JSONObject().apply {
                put("UniqueID",edge.uniqueID); put("MinimumVersion",edge.minimumVersion); put("IsRequired",edge.isRequired)
            }) } })
            put("UpdateKeys",JSONArray(m.updateKeys))
        }.toString()
    }
}
