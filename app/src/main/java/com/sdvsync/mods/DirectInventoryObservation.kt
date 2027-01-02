package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import java.io.File
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes

/** Display-only metadata reconciliation. Explicit refresh bypasses every timestamp
 * shortcut; strict write/health paths still use their independent physical witnesses. */
internal object DirectInventoryObservation {
    data class Observation(val records: List<InventoryRecord>, val manifestsRead: Int, val reused: Int, val categories: Set<String> = emptySet(),
        val scoped: Boolean = false, val manifestReadBytes: Long = 0)
    private fun attrs(file: File): BasicFileAttributes =
        Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)

    // ctime detects an in-place edit even when the tool restores mtime.
    // Some Android storage providers do not expose unix attributes; the
    // bounded rotating audit still detects equal-metadata changes there.
    private fun timestamp(file: File, attributes: BasicFileAttributes): String =
        attributes.lastModifiedTime().toString() + "|" + (runCatching {
            Files.getAttribute(file.toPath(), "unix:ctime", NOFOLLOW_LINKS).toString()
        }.getOrNull() ?: attributes.creationTime().toString())

    internal fun evidence(manifest: File): InventoryEvidence {
        val a = attrs(manifest)
        val d = attrs(requireNotNull(manifest.parentFile))
        require(a.isRegularFile && !a.isSymbolicLink && a.size() in 0..262144L &&
            d.isDirectory && !d.isSymbolicLink) { "Unreadable mod manifest" }
        return InventoryEvidence(a.fileKey()?.toString().orEmpty(),timestamp(manifest, a),
            a.size(), d.fileKey()?.toString().orEmpty(), timestamp(requireNotNull(manifest.parentFile), d))
    }

    fun observe(root: File, prior: InventoryImage?, force: Boolean, changedPaths: Set<String> = emptySet(),
                auditPaths: Set<String> = emptySet(), allowScope: Boolean = true, parse: (String) -> com.sdvsync.mods.models.ModManifest?): Observation {
        val old = prior?.records.orEmpty().associateBy { it.mod.folderName }
        val byDirectory = prior?.records.orEmpty().filter { it.evidence?.reusable == true }.groupBy { it.evidence!!.directoryKey }
        var read = 0
        var reused = 0
        var readBytes = 0L
        // Normalize observer events inside a known mod to its leaf. A manifest
        // appearing in an organizational folder turns the whole subtree into a mod.
        val scopes = if (!allowScope || prior == null || force || changedPaths.isEmpty() || changedPaths.size > 64) emptySet()
            else changedPaths.map { event ->
                var candidate = event
                if (candidate.substringAfterLast('/').equals("manifest.json",true) ||
                    candidate.substringAfterLast('/').equals("config.json",true))
                    candidate = candidate.substringBeforeLast('/', "")
                var ancestor = candidate
                while (ancestor.isNotEmpty() && ancestor !in old) ancestor = ancestor.substringBeforeLast('/', "")
                ancestor.ifEmpty { candidate }
            }.toSet().let { candidates ->
                if (candidates.any { !ModTreePaths.valid(it) } ||
                    candidates.any { candidate -> old.keys.any { it.equals(candidate,true) && it != candidate } })
                    emptySet()
                else candidates.filter { path -> candidates.none { it != path && path.startsWith("$it/") } }.toSet()
            }
        val observedCategories = linkedSetOf<String>()
        val scopeCache = ModTreePaths.ResolveCache()
        fun boundaries(subtree: String?) = ModTreePaths.reviewManifests(root,subtree, observedCategories, scopeCache) { folder ->
            if (force) false else {
                val remembered = old[ModTreePaths.relative(root,folder)]?.evidence
                remembered?.reusable == true && runCatching {
                    val directory = attrs(folder)
                    directory.isDirectory && directory.fileKey()?.toString() == remembered.directoryKey &&
                        timestamp(folder, directory) == remembered.directoryTime &&
                        Files.isRegularFile(File(folder,"manifest.json").toPath(),NOFOLLOW_LINKS) &&
                        File(folder,"manifest.json").length() in 1..262144L
                }.getOrDefault(false)
            }
        }
        val scoped = scopes.isNotEmpty()
        val candidates = if (scoped) {
            // A removed parent or ambiguous case alias may invalidate a scoped
            // path. Fall back to the safe bounded boundary traversal, not guessed rows.
            runCatching { scopes.flatMap(::boundaries) }.getOrElse { return observe(root,prior,force,changedPaths,auditPaths,false,parse) }
        } else boundaries(null)
        require(candidates.size <= ModTreePaths.MAX_MOD_FOLDERS) { "Mod inventory exceeds metadata budget" }
        var manifestBytes = 0L
        val rows = candidates.mapNotNull { candidate ->
            if (!candidate.validLayout) return@mapNotNull null
            val file = candidate.file
            val folder = requireNotNull(file.parentFile)
            val path = ModTreePaths.relative(root,folder)
            val before = evidence(file)
            manifestBytes += before.size
            require(manifestBytes <= 32L * 1024 * 1024) { "Mod manifests exceed metadata budget" }
            val exact = old[path]
            val cached = exact ?: byDirectory[before.directoryKey]?.singleOrNull()?.takeIf { it.evidence?.manifestKey == before.manifestKey && before.reusable }
            val directlyDirty = path in auditPaths || changedPaths.any { event -> event.isEmpty() || event == path ||
                event.equals("$path/manifest.json", true) || event.equals("$path/config.json", true) }
            val manifest = if (!force && !directlyDirty && before.reusable && cached != null && cached.evidence == before) {
                reused++
                cached.mod.manifest
            } else {
                read++
                readBytes += before.size
                val bytes = ByteArray(before.size.toInt())
                Files.newInputStream(file.toPath(),READ,NOFOLLOW_LINKS).use { stream ->
                    val input = DataInputStream(stream)
                    input.readFully(bytes)
                    check(input.read() == -1) { "Manifest changed during scan" }
                }
                check(evidence(file) == before) { "Manifest changed during scan" }
                parse(bytes.toString(Charsets.UTF_8)) ?: return@mapNotNull null
            }
            val mod = InstalledMod(manifest,path,folder.absolutePath,
                !ModTreePaths.disabled(path) && !folder.name.endsWith(".disabled"),
                file.lastModified(), hasConfig = ModConfigBytes.present(folder))
            InventoryRecord(mod,before)
        }
        val unchanged = if (scoped) prior!!.records.filter { record ->
            scopes.none { record.mod.folderName == it || record.mod.folderName.startsWith("$it/") }
        } else emptyList()
        require(unchanged.size + rows.size <= ModTreePaths.MAX_MOD_FOLDERS &&
            unchanged.sumOf { it.evidence?.size ?: 0L } + manifestBytes <= 32L * 1024 * 1024)
        val categories = if (scoped) prior!!.categories.filterNot { path ->
            scopes.any { path == it || path.startsWith("$it/") }
        }.toSet() + observedCategories else observedCategories
        return Observation(unchanged + rows,read,reused, categories, scoped, readBytes)
    }
}
