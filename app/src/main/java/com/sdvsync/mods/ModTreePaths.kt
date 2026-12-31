package com.sdvsync.mods

import com.sdvsync.local.PlatformStoragePaths
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.Locale

/** Every mod identity is a bounded relative path under one canonical Mods root. */
internal object ModTreePaths {
    private const val MAX_DEPTH = 48
    private const val MAX_ENTRIES = 250000
    // Physical operation/health budget, not a profile membership limit.
    const val MAX_MOD_FOLDERS = 10_000
    private fun reserved(name: String) = listOf(".m5-", ".m8-", ".m9-batch-", ".m25-")
        .any { name.startsWith(it, ignoreCase = true) }
    private fun validSegment(name: String) = name.isNotBlank() && name != "." &&
        !name.startsWith("..") && !reserved(name) &&
        name.none { it in "/\\\\:|<>?*\"" || it.isISOControl() }

    fun valid(path: String): Boolean = path.length in 1..2048 &&
        path.split('/').let { it.size <= MAX_DEPTH && it.all(::validSegment) }

    fun relative(root: File, target: File): String =
        target.absoluteFile.relativeTo(root.absoluteFile).invariantSeparatorsPath.also {
            require(valid(it)) { "Unsafe relative mod path" }
        }

    private fun exists(file: File) = Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    /** One case-folded directory index per read/rename phase; never retained across operations. */
    internal class ResolveCache {
        private val directories = HashMap<String, Map<String, List<File>>>()
        fun entries(parent: File): Map<String, List<File>> = directories.getOrPut(parent.absolutePath) {
            requireNotNull(parent.listFiles()) { "Unreadable mod parent" }
                .groupBy { it.name.lowercase(Locale.ROOT) }
        }
    }

    /** Parents must already be real directories, not mod roots or aliases. */
    fun resolve(root: File, path: String, cache: ResolveCache? = null): File {
        require(valid(path) && PlatformStoragePaths.inspect(root).safe &&
            !Files.isSymbolicLink(root.toPath())) { "Unsafe mod path" }
        val canonical = root.canonicalFile
        var current = root
        val parts = path.split('/')
        for ((index, segment) in parts.withIndex()) {
            if (current.isDirectory) {
                val matches = if (cache != null) cache.entries(current)[segment.lowercase(Locale.ROOT)].orEmpty()
                    else requireNotNull(current.listFiles()) { "Unreadable mod parent" }
                        .filter { it.name.equals(segment, ignoreCase = true) }
                require(matches.size <= 1 && (matches.isEmpty() || matches.single().name == segment)) {
                    "Case-ambiguous mod path"
                }
            } else require(current == root && !exists(root)) { "Missing mod parent" }
            current = File(current, segment)
            require(!Files.isSymbolicLink(current.toPath())) { "Linked mod path" }
            if (index != parts.lastIndex) {
                require(current.isDirectory && (if (cache != null) "manifest.json" !in cache.entries(current)
                    else requireNotNull(current.listFiles()).none { it.name.equals("manifest.json", true) })) {
                    "Category must be an existing organizational folder"
                }
            }
        }
        require(current.canonicalFile.toPath().startsWith(canonical.toPath()) &&
            current.canonicalFile != canonical) { "Mod path escaped Mods" }
        return current
    }

    fun disjoint(paths: List<String>): Boolean {
        val keys = paths.map { it.lowercase(Locale.ROOT) }.toHashSet()
        if (keys.size != paths.size) return false
        // Check all actual ancestors, not every pair of paths. Also handles
        // nonadjacent lexicographic entries (A, A-b, A/Child).
        return keys.none { path ->
            var slash = path.indexOf('/')
            var overlap = false
            while (slash >= 0 && !overlap) {
                overlap = path.substring(0, slash) in keys
                slash = path.indexOf('/', slash + 1)
            }
            overlap
        }
    }

    fun disabled(path: String): Boolean = path.split('/').any { it.startsWith(".") }
    fun hiddenParent(path: String): Boolean = path.substringBeforeLast('/', "").split('/')
        .any { it.startsWith(".") }
    fun toggle(path: String, enable: Boolean): String {
        require(valid(path) && !hiddenParent(path)) { "Enable the hidden category manually first" }
        val leaf = path.substringAfterLast('/')
        return path.substringBeforeLast('/', "").let { parent ->
            val name = if (enable) leaf.removePrefix(".") else if (leaf.startsWith(".")) leaf else ".$leaf"
            (if (parent.isEmpty()) name else "$parent/$name").also { require(valid(it)) }
        }
    }

    /** Legacy suffixes are accepted for enable and for the exact inverse in recovery. */
    fun membershipToggle(path: String, enable: Boolean): String {
        require(valid(path) && !hiddenParent(path))
        if (!enable) return toggle(path, false)
        if (path.substringAfterLast('/').startsWith(".")) return toggle(path, true).also { require(!it.endsWith(".disabled")) }
        val leaf = path.substringAfterLast('/')
        require(leaf.endsWith(".disabled"))
        return path.removeSuffix(".disabled").also { require(valid(it)) }
    }

    fun membershipPair(from: String, to: String): Boolean =
        runCatching { membershipToggle(from, true) == to }.getOrDefault(false) ||
        runCatching { membershipToggle(to, true) == from }.getOrDefault(false)

    fun category(root: File, path: String): String {
        if (path.isBlank()) return ""
        require(!disabled(path)) { "Hidden categories are not install destinations" }
        val directory = resolve(root, path)
        require(directory.isDirectory && requireNotNull(directory.listFiles()).none { it.name.equals("manifest.json", true) }) {
            "Select an existing organizational folder"
        }
        return path
    }

    /** Categories include empty folders, but never mod asset subdirectories or transaction workspaces. */
    fun categories(root: File): List<String> {
        if (!exists(root)) return emptyList()
        require(root.isDirectory && PlatformStoragePaths.inspect(root).safe && !Files.isSymbolicLink(root.toPath())) {
            "Mods inventory unavailable"
        }
        val categories = mutableListOf<String>()
        var entries = 0
        fun walk(dir: File, depth: Int) {
            require(depth <= MAX_DEPTH && !Files.isSymbolicLink(dir.toPath()))
            val children = requireNotNull(dir.listFiles()) { "Unreadable category" }
            entries += children.size
            require(entries <= MAX_ENTRIES && children.map { it.name.lowercase(Locale.ROOT) }.distinct().size == children.size) {
                "Ambiguous category inventory"
            }
            if (children.any { it.name.equals("manifest.json", true) }) return
            if (depth > 0) categories += relative(root, dir)
            for (child in children) {
                if (depth == 0 && reserved(child.name)) continue
                require(!Files.isSymbolicLink(child.toPath())) { "Linked category entry" }
                if (child.isDirectory) {
                    require(validSegment(child.name)) { "Unsafe category name" }
                    walk(child, depth + 1)
                }
            }
        }
        walk(root, 0)
        return categories.sorted()
    }

    internal data class ReviewManifest(val file: File, val validLayout: Boolean)

    /**
     * Installation identity lookup, not a whole-library health scan. A directory
     * containing a manifest is a mod boundary, never an organizational category.
     * Consuming a manifest does not traverse its assets (even if malformed).
     * Full health scans still diagnose nested manifests and unsafe asset trees.
     */
    fun reviewManifests(root: File, subtree: String? = null, observedCategories: MutableSet<String>? = null, scopeCache: ResolveCache? = null, knownLeaf: (File) -> Boolean = { false }): List<ReviewManifest> {
        require(PlatformStoragePaths.inspect(root).safe && !Files.isSymbolicLink(root.toPath())) {
            "Mods inventory unavailable"
        }
        if (!exists(root)) return emptyList()
        require(root.isDirectory) { "Mods inventory unavailable" }
        val found = mutableListOf<ReviewManifest>()
        var entries = 0
        fun walk(dir: File, depth: Int, safeLayout: Boolean) {
            require(depth <= MAX_DEPTH && !Files.isSymbolicLink(dir.toPath())) { "Unsafe Mods inventory" }
            // Display-only caller may reuse a positively identified unchanged manifest boundary.
            // Strict installation/profile callers never supply this shortcut.
            if (depth > 0 && safeLayout && knownLeaf(dir)) {
                val manifest = File(dir, "manifest.json")
                require(++entries <= MAX_ENTRIES && Files.isRegularFile(manifest.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                    manifest.length() in 1..262144L) { "Cached mod boundary changed" }
                found += ReviewManifest(manifest, true)
                return
            }
            val children = requireNotNull(dir.listFiles()) {
                "Unreadable Mods directory: ${dir.relativeTo(root).invariantSeparatorsPath.ifBlank { "Mods root" }}"
            }
            entries += children.size
            require(entries <= MAX_ENTRIES) { "Mods identity lookup exceeds scan limit" }
            val groups = children.groupBy { it.name.lowercase(Locale.ROOT) }
            val candidates = groups["manifest.json"].orEmpty()
            for (manifest in candidates) {
                require(!Files.isSymbolicLink(manifest.toPath()) && manifest.isFile && manifest.length() <= 262144L) {
                    "Unreadable or oversized installed manifest: ${manifest.relativeTo(root).invariantSeparatorsPath}"
                }
                found += ReviewManifest(manifest, safeLayout && depth > 0 &&
                    candidates.size == 1 && manifest.name == "manifest.json")
            }
            // Crucial for large content packs: do NOT descend into their asset trees.
            if (depth > 0 && candidates.isNotEmpty()) return
            if (depth > 0 && safeLayout && candidates.isEmpty()) observedCategories?.let {
                require(it.size < MAX_ENTRIES) { "Category metadata exceeds scan budget" }
                it.add(relative(root, dir))
            }
            for (file in children) {
                if (depth == 0 && reserved(file.name)) continue
                require(!Files.isSymbolicLink(file.toPath())) { "Linked Mods entry: ${file.relativeTo(root).invariantSeparatorsPath}" }
                if (file.isDirectory) {
                    walk(file, depth + 1, safeLayout && candidates.isEmpty() &&
                        validSegment(file.name) && groups[file.name.lowercase(Locale.ROOT)]?.size == 1)
                } else require(file.isFile) { "Special Mods entry" }
            }
        }
        if (subtree == null) walk(root, 0, true)
        else {
            // Scoped display reconciliation only. Resolve the exact relative path
            // against real organizational parents with the same case/link guards.
            val folder = resolve(root, subtree, scopeCache)
            if (Files.notExists(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyList()
            if (Files.isRegularFile(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyList()
            require(Files.isDirectory(folder.toPath(), LinkOption.NOFOLLOW_LINKS)) { "Unknown mod subtree" }
            walk(folder, subtree.count { it == '/' } + 1, true)
        }
        return found
    }

    /** Inventory is fail-closed on unreadable/symlinked/case-colliding categories.
     * A manifest marks a leaf mod; nested SMAPI manifests under a mod are ambiguous. */
    fun manifests(root: File): List<File> {
        if (!exists(root)) return emptyList()
        require(root.isDirectory && PlatformStoragePaths.inspect(root).safe &&
            !Files.isSymbolicLink(root.toPath())) { "Mods inventory unavailable" }
        val found = mutableListOf<File>()
        var entries = 0
        fun walk(dir: File, depth: Int, containingMod: Boolean) {
            require(depth <= MAX_DEPTH && !Files.isSymbolicLink(dir.toPath())) { "Unsafe Mods inventory" }
            val children = requireNotNull(dir.listFiles()) { "Unreadable Mods directory: ${dir.relativeTo(root).invariantSeparatorsPath.ifBlank { "Mods root" }}" }
            entries += children.size
            require(entries <= MAX_ENTRIES) { "Mods inventory exceeds scan limit" }
            require(children.map { it.name.lowercase(Locale.ROOT) }.distinct().size == children.size) {
                "Case-ambiguous Mods inventory: ${dir.relativeTo(root).invariantSeparatorsPath.ifBlank { "Mods root" }}"
            }
            val manifest = children.singleOrNull { it.name.equals("manifest.json", true) }
            if (manifest != null) {
                require(manifest.name == "manifest.json" && depth > 0 && !containingMod && manifest.isFile &&
                    !Files.isSymbolicLink(manifest.toPath()) &&
                    manifest.length() in 1..262144L) { "Ambiguous or unsafe mod manifest: ${manifest.relativeTo(root).invariantSeparatorsPath}" }
                found += dir
            }
            for (file in children) {
                if (depth == 0 && reserved(file.name)) continue // Historical transaction workspaces.
                require(!Files.isSymbolicLink(file.toPath())) { "Linked Mods entry" }
                if (file.isDirectory) {
                    if (manifest == null && !containingMod) require(validSegment(file.name)) {
                        "Unsafe organizational folder name"
                    }
                    walk(file, depth + 1, containingMod || manifest != null)
                } else require(file.isFile) { "Special Mods entry" }
            }
        }
        walk(root, 0, false)
        return found
    }
}
