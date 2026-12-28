package com.sdvsync.local

import com.sdvsync.mods.ModTreePaths
import com.sdvsync.mods.models.ModManifest
import java.io.InputStream
import java.util.Locale

/** Deliberately separate from InstalledMod and every mutation/compatibility approval path. */
internal object LocalFolderPreview {
    const val MAX_CHILDREN = 4096
    private const val MAX_ENTRIES = 20_000
    private const val MAX_MODS = 500
    private const val MAX_DEPTH = 24
    private const val MAX_MANIFEST = 262_144
    private const val MAX_BYTES = 8 * 1024 * 1024

    data class Child(val name: String, val directory: Boolean, val readable: Boolean = true)
    interface Reader {
        fun children(relative: String): List<Child>?
        fun open(relative: String): InputStream?
    }
    data class Mod(val folder: String, val name: String, val version: String)
    data class Result(val readable: Boolean, val incomplete: Boolean = false,
                      val mods: List<Mod> = emptyList(), val visibleEntries: Int = 0)

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val read = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (read < 0) break
            if (read == 0) throw java.io.IOException("No progress")
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    fun validName(name: String): Boolean = name.length in 1..255 && name != "." && name != ".." &&
        name.none { it in "/\\:" || it.isISOControl() }

    fun inspect(reader: Reader, destination: LocalFolderReadPolicy.Destination,
                parse: (String) -> ModManifest?): Result {
        fun list(relative: String): List<Child>? = try { reader.children(relative) } catch (_: Exception) { null }
        val root = list("") ?: return Result(false)
        if (root.size > MAX_CHILDREN) return Result(false)
        if (destination == LocalFolderReadPolicy.Destination.GAME_FILES)
            return Result(true, root.any { !it.readable || !validName(it.name) }, visibleEntries = root.size)

        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15)
        val mods = mutableListOf<Mod>()
        var incomplete = false
        var stopped = false
        var entries = 0
        var bytes = 0
        fun walk(relative: String, depth: Int, children: List<Child>) {
            if (stopped) return
            if (System.nanoTime() >= deadline) { incomplete = true; stopped = true; return }
            if (depth > MAX_DEPTH || children.size > MAX_CHILDREN ||
                entries + children.size > MAX_ENTRIES) {
                incomplete = true; stopped = true; return
            }
            entries += children.size
            val groups = children.groupBy { it.name.lowercase(Locale.ROOT) }
            if (groups.values.any { it.size != 1 }) incomplete = true
            val candidates = groups["manifest.json"].orEmpty()
            if (candidates.isNotEmpty()) {
                if (relative.isEmpty() || candidates.size != 1 ||
                    candidates.single().name != "manifest.json" || candidates.single().directory ||
                    !candidates.single().readable) { incomplete = true; return }
                if (mods.size >= MAX_MODS || bytes >= MAX_BYTES) {
                    incomplete = true; stopped = true; return
                }
                val manifest = try {
                    reader.open("$relative/manifest.json")?.use { input ->
                        val budget = minOf(MAX_MANIFEST, MAX_BYTES - bytes)
                        val data = readBounded(input, budget + 1)
                        bytes += data.size
                        if (data.size > budget) null else {
                            val text = data.toString(Charsets.UTF_8)
                            if ('\uFFFD' in text || '\u0000' in text) null else parse(text)
                        }
                    }
                } catch (_: Exception) { null }
                if (manifest == null || manifest.name.isBlank() || manifest.version.isBlank() ||
                    manifest.uniqueID.isBlank()) incomplete = true
                else mods += Mod(relative, manifest.name.take(256), manifest.version.take(128))
                // Do not recurse into a mod's assets. This is an observation, not a health audit.
                return
            }
            for (child in children.sortedBy { it.name }) {
                if (stopped) break
                if (System.nanoTime() >= deadline) { incomplete = true; stopped = true; break }
                if (!child.readable || !validName(child.name) ||
                    groups[child.name.lowercase(Locale.ROOT)]?.size != 1) { incomplete = true; continue }
                if (!child.directory) continue
                val path = if (relative.isEmpty()) child.name else "$relative/${child.name}"
                if (!ModTreePaths.valid(path)) { incomplete = true; continue }
                val nested = list(path)
                if (nested == null) incomplete = true else walk(path, depth + 1, nested)
            }
        }
        walk("", 0, root)
        return Result(true, incomplete, mods.sortedBy { it.name.lowercase(Locale.ROOT) }, root.size)
    }
}
