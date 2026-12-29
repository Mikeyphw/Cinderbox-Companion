package com.sdvsync.mods

import com.sdvsync.local.PlatformStoragePaths
import org.json.JSONArray
import org.json.JSONObject
import com.sdvsync.util.JsonText
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** Bounded, read-only observation. Never resolves CP tokens, executes a mod, writes files or authorizes repair. */
internal object ModConflictScanner {
    private const val MAX_FILES = 40_000
    private const val MAX_DEPTH = 48
    private const val MAX_PATH_CHARS = 4_000_000
    private const val MAX_SCOPE_KEYS = 100_000
    private const val MAX_HASH_BYTES = 128L * 1024 * 1024
    private const val MAX_ONE_HASH = 16L * 1024 * 1024
    private const val MAX_JSON = 512 * 1024
    private const val MAX_JSON_TOTAL = 16L * 1024 * 1024
    private const val MAX_PATCHES = 12_000
    private const val MAX_INCLUDES = 1024
    private const val MAX_FINDINGS = 500
    private val extensions = setOf("dll", "xnb", "png", "jpg", "jpeg", "webp", "tbin", "tmx", "tsx", "ogg", "wav", "mp3")
    private val noFollow = LinkOption.NOFOLLOW_LINKS
    private fun key(s: String) = ModConflictPolicy.key(s)

    fun scan(root: File, inventory: ModHealthReport): ConflictScan {
        val files = mutableListOf<ModFileOwner>()
        val findings = mutableListOf<ConflictFinding>()
        val patches = mutableListOf<AssetPatch>()
        var complete = inventory.complete && inventory.omittedIssues == 0
        var omitted = 0
        var unresolved = 0
        var visited = 0
        var pathChars = 0
        var scopeKeys = 0
        var hashedBytes = 0L
        var jsonBytes = 0L
        var includes = 0
        var stopped = false
        fun finding(item: ConflictFinding) {
            if (findings.size < MAX_FINDINGS) {
                if (item.owners.size > 64 || item.paths.size > 128) {
                    omitted++
                    findings += item.copy(owners = item.owners.take(64), paths = item.paths.take(128),
                        explanation = item.explanation + " Owner/path display capped; use file search for more.")
                } else findings += item
            } else omitted++
        }
        fun unknown() { unresolved++; complete = false }
        fun finish() = ConflictScan(root.absolutePath, inventory.entries, files.toList(), findings.sortedWith(
            compareBy<ConflictFinding> { it.kind }.thenBy { it.subject }), complete && omitted == 0, unresolved, omitted, hashedBytes)
        if (!PlatformStoragePaths.inspect(root).safe || !Files.isDirectory(root.toPath(), noFollow) ||
            inventory.root != root.absolutePath) { unknown(); return finish() }
        val canonical = try { root.canonicalFile.toPath() } catch (_: Exception) { unknown(); return finish() }
        fun safe(path: Path): Boolean = PlatformStoragePaths.inspect(path.toFile()).safe &&
            path.toFile().canonicalFile.toPath().startsWith(canonical) && !Files.isSymbolicLink(path)
        fun walk(mod: ModHealthEntry, directory: Path, relative: String, depth: Int) {
            if (stopped) return
            if (depth > MAX_DEPTH) { unknown(); return }
            try {
                if (!safe(directory) || !Files.isDirectory(directory, noFollow)) { unknown(); return }
                Files.newDirectoryStream(directory).use { stream ->
                    for (path in stream) {
                        if (++visited > MAX_FILES) { stopped = true; unknown(); break }
                        val rel = if (relative.isEmpty()) path.fileName.toString() else "$relative/${path.fileName}"
                        if (!ModTreePaths.valid("${mod.path}/$rel") || !safe(path)) { unknown(); continue }
                        val attr = Files.readAttributes(path, BasicFileAttributes::class.java, noFollow)
                        when {
                            attr.isDirectory -> {
                                // A second manifest is not a private asset: do not attribute its subtree to the parent.
                                if (Files.exists(path.resolve("manifest.json"), noFollow)) unknown()
                                else walk(mod, path, rel, depth + 1)
                            }
                            attr.isRegularFile -> {
                                val chars = mod.path.length + rel.length + 1
                                if (chars > MAX_PATH_CHARS - pathChars) { stopped = true; unknown(); break }
                                pathChars += chars
                                files += ModFileOwner(mod, rel, attr.size())
                            }
                            else -> unknown()
                        }
                        if (stopped) break
                    }
                }
            } catch (_: Exception) { unknown() }
        }

        for (entry in inventory.entries) {
            if (stopped) break
            try {
                val dir = ModTreePaths.resolve(root, entry.path).toPath()
                walk(entry, dir, "", 0)
            } catch (_: Exception) { unknown() }
        }
        // Enabled files only for potential runtime conflicts; all observed owners remain searchable.
        val enabled = files.filter { it.mod.enabled }
        val payloads = enabled.filter { it.bytes > 0 && key(it.relative.substringAfterLast('.', "")) in extensions }
        for ((name, candidates) in enabled.filter { key(it.relative).endsWith(".dll") }
            .groupBy { key(it.relative.substringAfterLast('/')) }) {
            ModConflictPolicy.library(name, candidates)?.let(::finding)
        }
        val sizeGroups = payloads.groupBy { it.bytes }.filterValues { ModConflictPolicy.differentOwners(it.map { file -> file.mod }) }
        val byDigest = mutableMapOf<String, MutableList<ModFileOwner>>()
        for ((size, candidates) in sizeGroups.toSortedMap()) {
            if (size > MAX_ONE_HASH) { unknown(); continue }
            for (file in candidates) {
                if (size > MAX_HASH_BYTES - hashedBytes) { unknown(); break }
                try {
                    val path = root.toPath().resolve(file.path)
                    check(safe(path) && Files.isRegularFile(path, noFollow))
                    val before = Files.readAttributes(path, BasicFileAttributes::class.java, noFollow)
                    check(before.size() == size)
                    val digest = MessageDigest.getInstance("SHA-256")
                    var read = 0L
                    Files.newInputStream(path, StandardOpenOption.READ, noFollow).use { stream ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val count = stream.read(buffer, 0, minOf(buffer.size.toLong(), size - read + 1).toInt())
                            if (count < 0) break
                            check(count > 0)
                            read += count
                            hashedBytes += count
                            check(read <= size && hashedBytes <= MAX_HASH_BYTES)
                            digest.update(buffer, 0, count)
                        }
                    }
                    val after = Files.readAttributes(path, BasicFileAttributes::class.java, noFollow)
                    check(read == size && before.size() == after.size() && before.lastModifiedTime() == after.lastModifiedTime() &&
                        before.fileKey() == after.fileKey())
                    val hash = digest.digest().joinToString("") { "%02x".format(it) }
                    byDigest.getOrPut(hash) { mutableListOf() }.add(file)
                } catch (_: Exception) { unknown() }
            }
        }
        byDigest.forEach { (digest, same) -> ModConflictPolicy.duplicate(digest, same)?.let(::finding) }

        // Index before parsing; includes cannot escape their owning pack or read arbitrary log paths.
        val filesByMod = files.groupBy { it.mod.path }.mapValues { (_, owned) -> owned.associateBy { it.relative } }
        fun readDocument(file: ModFileOwner): JSONObject {
            val path = root.toPath().resolve(file.path)
            check(file.bytes in 1..MAX_JSON.toLong() && file.bytes <= MAX_JSON_TOTAL - jsonBytes &&
                safe(path) && Files.isRegularFile(path, noFollow))
            val before = Files.readAttributes(path, BasicFileAttributes::class.java, noFollow)
            check(before.size() == file.bytes)
            val data = Files.newInputStream(path, StandardOpenOption.READ, noFollow).use { stream ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = stream.read(buffer, 0, minOf(buffer.size.toLong(), file.bytes - output.size() + 1).toInt())
                    if (n < 0) break
                    check(n > 0)
                    jsonBytes += n
                    check(output.size() + n <= file.bytes && jsonBytes <= MAX_JSON_TOTAL)
                    output.write(buffer, 0, n)
                }
                output.toByteArray()
            }
            val after = Files.readAttributes(path, BasicFileAttributes::class.java, noFollow)
            check(data.size.toLong() == file.bytes && before.lastModifiedTime() == after.lastModifiedTime() &&
                before.size() == after.size() && before.fileKey() == after.fileKey())
            val text = data.toString(Charsets.UTF_8).removePrefix("\uFEFF")
            check(text.none { it == '\u0000' || it == '\uFFFD' } && boundedJson(text))
            return JSONObject(JsonText.comments(text, trailingCommas = true))
        }
        for (mod in inventory.entries.filter { it.enabled && it.manifest.contentPackFor?.uniqueID.equals("Pathoschild.ContentPatcher", true) }) {
            val owned = filesByMod[mod.path].orEmpty()
            val visiting = mutableSetOf<String>()
            fun parse(relative: String, inheritedConditional: Boolean, depth: Int) {
                if (depth > 12 || includes >= MAX_INCLUDES || patches.size >= MAX_PATCHES ||
                    !ModTreePaths.valid(relative) || !visiting.add(relative)) { unknown(); return }
                includes++
                try {
                    val file = requireNotNull(owned[relative])
                    val obj = readDocument(file)
                    val changes = field(obj, "Changes") as? JSONArray ?: error("Missing Changes")
                    for (i in 0 until changes.length()) {
                        if (patches.size >= MAX_PATCHES || i >= MAX_PATCHES) { unknown(); break }
                        val patch = changes.optJSONObject(i)
                        if (patch == null) { unknown(); continue }
                        val action = (field(patch, "Action") as? String)?.let(::key)
                        val conditional = inheritedConditional || field(patch, "When") != null
                        if (action == "include") {
                            val from = field(patch, "FromFile") as? String
                            if (from == null || !literal(from) || !from.endsWith(".json", true)) unknown()
                            else parse(from.replace('\\', '/'), conditional, depth + 1)
                            continue
                        }
                        if (action !in setOf("load", "editdata", "editimage", "editmap")) { unknown(); continue }
                        val rawTarget = field(patch, "Target") as? String
                        if (rawTarget == null || rawTarget.length > 2048) { unknown(); continue }
                        val targets = rawTarget.split(',').map { it.trim() }
                        if (targets.size > 32) { unknown(); continue }
                        val scope = if (action == "editdata") entryScope(patch) else null
                        val entries = if (scope != null && scope.size > MAX_SCOPE_KEYS - scopeKeys) {
                            unknown(); null
                        } else {
                            scopeKeys += scope?.size ?: 0
                            scope
                        }
                        for (target in targets) {
                            if (patches.size >= MAX_PATCHES) { unknown(); break }
                            if (!literal(target) || !ModTreePaths.valid(target.replace('\\', '/'))) { unknown(); continue }
                            patches += AssetPatch(mod, file.path, i, requireNotNull(action), key(target.replace('\\', '/')), entries, conditional)
                        }
                    }
                } catch (_: Exception) { unknown() }
                finally { visiting.remove(relative) }
            }
            parse("content.json", false, 0)
        }
        patches.groupBy { it.target }.forEach { (target, same) -> ModConflictPolicy.asset(target, same)?.let(::finding) }
        return finish()
    }

    /** Reject dynamic/ambiguous expressions. Never interpret tokens or game paths. */
    private fun literal(s: String) = s.length in 1..512 && s.none { it in "{}[]?*|," || it.isISOControl() }
    private fun field(obj: JSONObject, name: String): Any? {
        val keys = obj.keys().asSequence().filter { it.equals(name, true) }.toList()
        check(keys.size <= 1)
        return keys.singleOrNull()?.let { obj.opt(it) }?.takeUnless { it == JSONObject.NULL }
    }
    private fun entryScope(patch: JSONObject): Set<String>? {
        if (field(patch, "FromFile") != null || field(patch, "MoveEntries") != null || field(patch, "TextOperations") != null) return null
        val keys = mutableSetOf<String>()
        for (name in listOf("Entries", "Fields")) {
            val raw = field(patch, name) ?: continue
            val obj = raw as? JSONObject ?: return null
            for (entry in obj.keys()) {
                if (!literal(entry) || keys.size >= 1024) return null
                keys += key(entry)
            }
        }
        return keys.takeIf { it.isNotEmpty() }
    }

    /** Preflight before Android's recursive JSON parser, including quoted strings and comments. */
    internal fun boundedJson(text: String): Boolean {
        var depth = 0
        var i = 0
        var quote = '\u0000'
        while (i < text.length) {
            val c = text[i++]
            if (quote != '\u0000') {
                if (c == '\\') { if (i >= text.length) return false; i++ }
                else if (c == quote) quote = '\u0000'
            } else when {
                c == '"' || c == '\'' -> quote = c
                c == '/' && i < text.length && text[i] == '/' -> { while (i < text.length && text[i] != '\n' && text[i] != '\r') i++ }
                c == '#' -> { while (i < text.length && text[i] != '\n' && text[i] != '\r') i++ }
                c == '/' && i < text.length && text[i] == '*' -> {
                    val end = text.indexOf("*/", i + 1); if (end < 0) return false; i = end + 2
                }
                c == '{' || c == '[' -> { if (++depth > 32) return false }
                c == '}' || c == ']' -> { if (--depth < 0) return false }
            }
        }
        return depth == 0 && quote == '\u0000'
    }
}
