package com.sdvsync.local

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.sdvsync.BuildConfig
import com.sdvsync.cinderbox.CinderboxPaths
import com.sdvsync.mods.ModManifestParser
import com.sdvsync.fileaccess.FileAccessDetector
import com.sdvsync.fileaccess.ShizukuFileAccess
import com.sdvsync.fileaccess.PrivilegedLocalRead
import com.sdvsync.fileaccess.RootLocalReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption

/**
 * Only fixed Cinderbox Mods/GameFiles roots. No save preferences, arbitrary privileged
 * paths, or write methods. A read grant cannot authorize a transaction.
 */
internal class CinderboxReadAccess(private val context: Context) {
    enum class Provider { DIRECT, DOCUMENT_TREE, SHIZUKU, ROOT, NONE }
    data class Observation(val state: LocalFolderState, val provider: Provider,
                           val preview: LocalFolderPreview.Result? = null,
                           val attempts: List<String> = emptyList())
    private val prefs = context.getSharedPreferences("cinderbox_read_trees_v1", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver

    private fun root(destination: LocalFolderReadPolicy.Destination): File =
        File(when (destination) {
            LocalFolderReadPolicy.Destination.MODS -> CinderboxPaths.MODS_DIR
            LocalFolderReadPolicy.Destination.GAME_FILES -> CinderboxPaths.GAME_FILES_DIR
        })

    private fun matches(destination: LocalFolderReadPolicy.Destination, uri: Uri): Boolean =
        !BuildConfig.CBNX_LAB && uri.scheme == "content" && DocumentsContract.isTreeUri(uri) &&
            LocalFolderReadPolicy.matchesTree(destination, uri.authority,
                runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull())

    /** Called only after the user selects the exact destination in Android's picker. */
    fun grant(destination: LocalFolderReadPolicy.Destination, uri: Uri): Boolean {
        if (!matches(destination, uri)) return false
        return try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission }) return false
            prefs.edit().putString(destination.name, uri.toString()).apply()
            true
        } catch (_: Exception) { false }
    }

    private fun tree(destination: LocalFolderReadPolicy.Destination): Uri? =
        runCatching {
            val uri = Uri.parse(prefs.getString(destination.name, null) ?: return null)
            uri.takeIf { matches(destination, it) &&
                resolver.persistedUriPermissions.any { grant -> grant.uri == it && grant.isReadPermission } }
        }.getOrNull()

    suspend fun observe(destination: LocalFolderReadPolicy.Destination): Observation {
        val folder = root(destination)
        val state = LocalFolderReadPolicy.state(folder)
        if (state == LocalFolderState.UNSAFE) return Observation(state, Provider.NONE)
        val parser = ModManifestParser()
        var best: Observation? = null
        val attempts = mutableListOf("Direct: ${state.name.lowercase(java.util.Locale.ROOT)}")
        fun finished(): Observation = checkNotNull(best).copy(attempts = attempts.toList())
        fun inspect(reader: LocalFolderPreview.Reader, provider: Provider): Boolean {
            val result = LocalFolderPreview.inspect(reader, destination, parser::parse)
            if (!result.readable) {
                attempts += "${provider.name}: read failed"
                return false
            }
            val previous = best?.preview
            // Do not replace already observed manifests with a smaller conflicting
            // result, or silently merge data returned by different providers.
            val count = if (destination == LocalFolderReadPolicy.Destination.MODS) result.mods.size else result.visibleEntries
            val priorCount = if (destination == LocalFolderReadPolicy.Destination.MODS)
                previous?.mods?.size ?: 0 else previous?.visibleEntries ?: 0
            if (previous == null || count > priorCount || (count == priorCount && !result.incomplete && previous.incomplete))
                best = Observation(LocalFolderState.READABLE, provider, result)
            attempts += "${provider.name}: ${if (result.incomplete) "partial" else "readable"}"
            // A directly visible empty folder may be a filtered view; inspect
            // authorized fallbacks before calling it empty.
            return !result.incomplete && count > 0 && count >= priorCount
        }
        if (state == LocalFolderState.READABLE &&
            inspect(DirectReader(folder), Provider.DIRECT)) return finished()
        if (!BuildConfig.CBNX_LAB) {
            val detector = FileAccessDetector(context)
            val preferred = detector.getPreferredStrategy()
            if (!preferred.equals("manual", ignoreCase = true)) {
                // Prefer already authorized Shizuku over an unnecessary su call.
                // The new IPC exposes ONLY fixed-root listing and Mods manifest reads.
                val service = ShizukuFileAccess.localReadService()
                if (service == null) attempts += if (ShizukuFileAccess.isAvailable())
                    "Shizuku: service not connected" else "Shizuku: not available or not authorized"
                if (service != null && inspect(object : LocalFolderPreview.Reader {
                    override fun children(relative: String): List<LocalFolderPreview.Child>? =
                        PrivilegedLocalRead.decode(service.listLocalReadFolder(destination.name, relative).toList())
                    override fun open(relative: String): InputStream =
                        ByteArrayInputStream(service.readLocalModManifest(destination.name, relative))
                }, Provider.SHIZUKU)) return finished()
                if (detector.isRootExplicitlyEnabled()) {
                    if (inspect(RootLocalReader(destination), Provider.ROOT)) return finished()
                } else attempts += "Root: not explicitly selected"
            } else attempts += "Privileged access: manual mode"
            val uri = tree(destination)
            if (uri == null) attempts += "Folder grant: absent or revoked"
            if (uri != null && inspect(TreeReader(uri), Provider.DOCUMENT_TREE)) return finished()
        }
        // Provider results are alternatives; never merge conflicting installation inventories.
        return best?.copy(attempts = attempts.toList()) ?:
            Observation(if (state == LocalFolderState.MISSING) state else LocalFolderState.UNAVAILABLE,
                Provider.NONE, attempts = attempts.toList())
    }

    private class DirectReader(private val root: File) : LocalFolderPreview.Reader {
        private fun resolve(relative: String): File {
            require(relative.isEmpty() || relative.split('/').all(LocalFolderPreview::validName))
            val file = if (relative.isEmpty()) root else File(root, relative)
            require(PlatformStoragePaths.inspect(file).safe && !Files.isSymbolicLink(file.toPath()))
            return file
        }
        override fun children(relative: String): List<LocalFolderPreview.Child>? =
            Files.newDirectoryStream(resolve(relative).toPath()).use { stream ->
                buildList {
                    for (entry in stream) {
                        if (size >= LocalFolderPreview.MAX_CHILDREN) return null
                        val directory = Files.isDirectory(entry, NOFOLLOW_LINKS)
                        val regular = Files.isRegularFile(entry, NOFOLLOW_LINKS)
                        add(LocalFolderPreview.Child(entry.fileName.toString(), directory, directory || regular))
                    }
                }
            }
        override fun open(relative: String): InputStream? {
            val path = resolve(relative).toPath()
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) return null
            return Files.newInputStream(path, StandardOpenOption.READ, NOFOLLOW_LINKS)
        }
    }

    private inner class TreeReader(private val uri: Uri) : LocalFolderPreview.Reader {
        private val base = DocumentsContract.getTreeDocumentId(uri)
        private fun id(relative: String): String {
            require(relative.isEmpty() || relative.split('/').all(LocalFolderPreview::validName))
            return if (relative.isEmpty()) base else "$base/$relative"
        }
        override fun children(relative: String): List<LocalFolderPreview.Child>? {
            val parent = id(relative)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(uri, parent)
            val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
            return resolver.query(children, columns, null, null, null)?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        if (size >= LocalFolderPreview.MAX_CHILDREN) return null
                        val name = cursor.getString(1).orEmpty()
                        val childId = cursor.getString(0)
                        val mime = cursor.getString(2)
                        val valid = LocalFolderPreview.validName(name) && childId == "$parent/$name" && !mime.isNullOrBlank()
                        add(LocalFolderPreview.Child(name, mime == DocumentsContract.Document.MIME_TYPE_DIR, valid))
                    }
                }
            }
        }
        override fun open(relative: String): InputStream? =
            resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(uri, id(relative)))
    }
}
