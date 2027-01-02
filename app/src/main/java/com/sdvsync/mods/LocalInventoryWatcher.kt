package com.sdvsync.mods

import android.os.FileObserver
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Best-effort Direct observer. Bounded watches prioritize organizational parents,
 * then mod leaves. Events only mark metadata dirty; no event authorizes a write. */
internal class LocalInventoryWatcher(private val dirty: (String) -> Unit) {
    private data class Watch(val observer: FileObserver, val category: Boolean, val valid: java.util.concurrent.atomic.AtomicBoolean)
    private val watches = linkedMapOf<String, Watch>()

    @Synchronized fun update(root: File, modPaths: List<String>, categoryPaths: Set<String> = emptySet()) {
        val parents = linkedSetOf("").apply { addAll(categoryPaths.sorted()) }
        modPaths.forEach { path ->
            var parent = path.substringBeforeLast('/', "")
            while (parent.isNotEmpty() && parents.add(parent)) parent = parent.substringBeforeLast('/', "")
        }
        val wanted = (parents + modPaths).take(MAX_WATCHES).associate { relative ->
            (if (relative.isEmpty()) root else File(root, relative)).absolutePath to relative
        }
        (watches.keys - wanted.keys).forEach { watches.remove(it)?.observer?.stopWatching() }
        for ((path, relative) in wanted) {
            val category = relative in parents
            if (watches[path]?.let { it.category == category && it.valid.get() } == true) continue // no disk access for unchanged watches
            watches.remove(path)?.observer?.stopWatching()
            runCatching {
                val folder = File(path)
                require(Files.isDirectory(folder.toPath(), NOFOLLOW_LINKS) &&
                    !Files.isSymbolicLink(folder.toPath()) &&
                    com.sdvsync.local.PlatformStoragePaths.inspect(folder).safe)
                val valid = java.util.concurrent.atomic.AtomicBoolean(true)
                @Suppress("DEPRECATION")
                val observer = object : FileObserver(path, FileObserver.CREATE or FileObserver.DELETE or
                    FileObserver.MOVED_FROM or FileObserver.MOVED_TO or FileObserver.CLOSE_WRITE or FileObserver.ATTRIB or
                    FileObserver.DELETE_SELF or FileObserver.MOVE_SELF) {
                    override fun onEvent(event: Int, path: String?) {
                        if (relative.isEmpty() && path != null &&
                            listOf(".m5-", ".m8-", ".m9-batch-", ".m25-").any { path.startsWith(it,true) }) return
                        if (category || path == null || path.equals("manifest.json",true) || path.equals("config.json",true)) {
                            val selfMoved = event and (FileObserver.DELETE_SELF or FileObserver.MOVE_SELF) != 0
                            if (selfMoved) valid.set(false)
                            val childMoved = event and (FileObserver.MOVED_FROM or FileObserver.MOVED_TO) != 0
                            val affected = when {
                                selfMoved -> relative.substringBeforeLast('/', "")
                                category && childMoved && path == null -> relative
                                path == null -> relative
                                else -> listOf(relative,path).filter { it.isNotEmpty() }.joinToString("/")
                            }
                            dirty(affected)
                        }
                    }
                }
                observer.startWatching()
                watches[path] = Watch(observer,category,valid)
            }
        }
    }

    @Synchronized fun clear() {
        watches.values.forEach { it.observer.stopWatching() }
        watches.clear()
    }
    companion object { private const val MAX_WATCHES = 256 }
}
