package com.sdvsync.console

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import com.sdvsync.BuildConfig
import com.sdvsync.fileaccess.FileAccessDetector
import com.sdvsync.fileaccess.RootShell
import com.sdvsync.fileaccess.ShizukuFileAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

internal enum class ConsoleMode { AUTO, DOCUMENT, TREE }
internal data class ConsoleSelection(val mode: ConsoleMode, val uri: String? = null, val kind: ConsoleLogKind = ConsoleLogKind.LIVE)
internal data class ConsoleObservation(val log: LogWindow, val provider: String, val documentUri: String? = null)

/** Explicit document/tree grants and fixed provider discovery; never requests permission or writes game data. */
internal class ConsoleLogAccess(private val context: Context) {
    private val resolver = context.contentResolver
    private var shizukuWorker: Thread? = null
    private var safWorker: Thread? = null
    private var lastProvider: String? = null
    @Volatile private var lastDiscovery = 0L
    fun requestDiscovery() { lastDiscovery = 0L }
    private val prefs = context.getSharedPreferences("smapi_console_source_v1", Context.MODE_PRIVATE)

    fun saved(): ConsoleSelection {
        val mode = runCatching { ConsoleMode.valueOf(prefs.getString("mode", "AUTO")!!) }.getOrDefault(ConsoleMode.AUTO)
        val uri = prefs.getString("uri", null)
        val kind = runCatching { ConsoleLogKind.valueOf(prefs.getString("kind", "LIVE")!!) }.getOrDefault(ConsoleLogKind.LIVE)
        return if (mode == ConsoleMode.AUTO || BuildConfig.CBNX_LAB || uri == null)
            ConsoleSelection(ConsoleMode.AUTO, kind = kind) else ConsoleSelection(mode, uri, kind)
    }

    fun select(mode: ConsoleMode, uri: Uri? = null, kind: ConsoleLogKind): ConsoleSelection? {
        if (mode == ConsoleMode.AUTO) {
            prefs.edit().remove("uri").putString("mode", mode.name).putString("kind", kind.name).apply()
            return ConsoleSelection(mode, kind = kind)
        }
        if (BuildConfig.CBNX_LAB || uri == null || uri.scheme != "content") return null
        if (mode == ConsoleMode.TREE && treeLocation(uri) == null) return null
        if (mode == ConsoleMode.DOCUMENT && DocumentsContract.isTreeUri(uri)) return null
        // A grant can be temporary. Keep it for this process but persist only with a readable grant.
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        if (resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission })
            prefs.edit().putString("mode", mode.name).putString("uri", uri.toString()).putString("kind", kind.name).apply()
        else prefs.edit().remove("uri").putString("mode", ConsoleMode.AUTO.name).putString("kind", kind.name).apply()
        return ConsoleSelection(mode, uri.toString(), kind)
    }

    private fun treeLocation(uri: Uri): ConsoleLogFiles.Location? {
        if (uri.authority != "com.android.externalstorage.documents" || !DocumentsContract.isTreeUri(uri)) return null
        val id = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
        if (id == null) return null
        return ConsoleLogFiles.Location.entries.singleOrNull { it.treeId() == id }
    }

    private fun document(uri: Uri, label: String): LogWindow? {
        val descriptor = resolver.openFileDescriptor(uri, "r") ?: return null
        return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { ConsoleLogFiles.window(it, label) }
    }

    private fun treeDocument(uri: Uri, kind: ConsoleLogKind): Pair<Uri, String>? {
        val loc = treeLocation(uri) ?: return null
        // Query the exact child every poll so a renamed/replaced latest log is re-resolved.
        val parent = DocumentsContract.getTreeDocumentId(uri)
        val childUri = DocumentsContract.buildChildDocumentsUriUsingTree(uri, parent)
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE)
        val id = resolver.query(childUri, columns, null, null, null)?.use { cursor ->
            val found = mutableMapOf<String, String>()
            var count = 0
            while (cursor.moveToNext()) {
                require(++count <= 4096)
                val name = cursor.getString(1)
                if (name in ConsoleLogFiles.names &&
                    cursor.getString(0) == "$parent/$name" &&
                    cursor.getString(2) != DocumentsContract.Document.MIME_TYPE_DIR) {
                    require(found.put(name, cursor.getString(0)) == null)
                }
            }
            found[kind.filename]?.let { kind.filename to it }
        } ?: return null
        return DocumentsContract.buildDocumentUriUsingTree(uri, id.second) to ConsoleLogFiles.source(loc, id.first)
    }

    private fun tree(uri: Uri, kind: ConsoleLogKind): ConsoleObservation? =
        treeDocument(uri, kind)?.let { (documentUri, label) ->
            document(documentUri, label)?.let { ConsoleObservation(it, "SAF", documentUri.toString()) }
        }

    /** Called for a confirmed upload, not from the polling loop. Never silently
     * sends the tail or switches to an unrelated provider/document on failure. */
    suspend fun completeLog(selection: ConsoleSelection, observed: ConsoleObservation): ByteArray = withContext(Dispatchers.IO) {
        require(!BuildConfig.CBNX_LAB)
        fun documentBytes(uri: Uri): CompleteConsoleLog {
            val descriptor = requireNotNull(resolver.openFileDescriptor(uri, "r")) { "Log unavailable" }
            return ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { ConsoleLogFiles.completeUpload(it, observed.log.source) }
        }
        val boundUri = observed.documentUri?.let(Uri::parse)
        val result = when (selection.mode) {
            ConsoleMode.DOCUMENT -> {
                require(observed.provider == "SAF" && boundUri?.toString() == selection.uri)
                documentBytes(requireNotNull(boundUri))
            }
            ConsoleMode.TREE -> {
                require(observed.provider == "SAF" &&
                    treeDocument(Uri.parse(requireNotNull(selection.uri)), selection.kind)?.first == boundUri)
                documentBytes(requireNotNull(boundUri))
            }
            ConsoleMode.AUTO -> when (observed.provider) {
                "Shizuku" -> {
                    require(ShizukuFileAccess.isAvailable())
                    val service = requireNotNull(ShizukuFileAccess.localReadService())
                    val task = FutureTask {
                        ParcelFileDescriptor.AutoCloseInputStream(service.openSmapiLogUploadFor(selection.kind == ConsoleLogKind.CRASH))
                            .use { ConsoleLogFiles.completeUpload(it, ConsoleLogFiles.source(ConsoleLogFiles.Location.DESKTOP, selection.kind.filename)) }
                    }
                    Thread(task, "smapi-upload-read").apply { isDaemon = true; start() }
                    try { task.get(15, TimeUnit.SECONDS) } finally { task.cancel(true) }
                }
                "Root" -> ConsoleLogFiles.decodeComplete(rootBytes(selection.kind, upload = true))
                "SAF" -> {
                    val grants = resolver.persistedUriPermissions.filter {
                        it.isReadPermission && treeLocation(it.uri) == ConsoleLogFiles.Location.DESKTOP
                    }
                    require(boundUri != null && grants.any { treeDocument(it.uri, selection.kind)?.first == boundUri })
                    documentBytes(requireNotNull(boundUri))
                }
                "Direct" -> ParcelFileDescriptor.AutoCloseInputStream(ConsoleLogFiles.openUpload(selection.kind))
                    .use { ConsoleLogFiles.completeUpload(it, ConsoleLogFiles.source(ConsoleLogFiles.Location.DESKTOP, selection.kind.filename)) }
                else -> error("Log provider unavailable; retry console access")
            }
        }
        result.verifiedBytes(observed.log)
    }

    suspend fun read(selection: ConsoleSelection): ConsoleObservation? = withContext(Dispatchers.IO) {
        if (selection.mode != ConsoleMode.AUTO) {
            if (BuildConfig.CBNX_LAB) return@withContext null
            val uri = Uri.parse(selection.uri ?: return@withContext null)
            return@withContext boundedSaf {
                if (selection.mode == ConsoleMode.TREE) tree(uri, selection.kind)
                else document(uri, "Selected document")?.let { ConsoleObservation(it, "SAF", uri.toString()) }
            }
        }
        val detector = FileAccessDetector(context)
        val preferred = detector.getPreferredStrategy()?.uppercase(java.util.Locale.ROOT)
        val providers = mutableListOf("Direct")
        val grants = if (BuildConfig.CBNX_LAB) emptyList() else runCatching {
            resolver.persistedUriPermissions.filter { it.isReadPermission && treeLocation(it.uri) == ConsoleLogFiles.Location.DESKTOP }
                .map { it.uri }.take(12)
        }.getOrDefault(emptyList())
        if (grants.isNotEmpty()) providers += "SAF"
        if (!BuildConfig.CBNX_LAB && preferred != "MANUAL") {
            if (ShizukuFileAccess.isAvailable()) providers += "Shizuku"
            if (detector.isRootExplicitlyEnabled()) providers += "Root"
        }
        val ordered = providers.sortedBy { if (it.equals(preferred, true)) 0 else if (it == "Direct") 1 else 2 }
        suspend fun probe(provider: String): ConsoleObservation? {
            if (provider == "SAF") return try {
                boundedSaf { grants.mapNotNull { uri -> runCatching { tree(uri, selection.kind) }.getOrNull() }.maxByOrNull { it.log.modifiedMs } }
            } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
            val window = try {
                when (provider) {
                    "Direct" -> ConsoleLogFiles.discover(selection.kind)
                    "Shizuku" -> ShizukuFileAccess.localReadService()?.let {
                        // Bound the app's wait; never allow a stuck binder to queue more reads.
                        if (shizukuWorker?.isAlive == true) null else {
                            val task = FutureTask { it.readSmapiConsoleWindowFor(selection.kind == ConsoleLogKind.CRASH) }
                            shizukuWorker = Thread(task, "smapi-shizuku-read").apply { isDaemon = true; start() }
                            try { ConsoleLogFiles.decode(task.get(5, TimeUnit.SECONDS)) }
                            finally { task.cancel(true) }
                        }
                    }
                    "Root" -> root(selection.kind)
                    else -> null
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { null }
            return window?.let { ConsoleObservation(it, provider) }
        }
        // Keep one provider hot between periodic discovery passes. An older readable
        // direct file must not mask a more recent log visible through authorized access.
        val now = android.os.SystemClock.elapsedRealtime()
        val hot = lastProvider?.takeIf { it in ordered }
        if (hot != null && lastDiscovery != 0L && now - lastDiscovery < 15_000L) {
            probe(hot)?.let { return@withContext it }
        }
        val best = ordered.mapNotNull { probe(it) }.maxByOrNull { it.log.modifiedMs }
        lastDiscovery = android.os.SystemClock.elapsedRealtime()
        lastProvider = best?.provider
        return@withContext best

    }

    /** An unresponsive document provider must not prevent future source selection
     * or launch an unbounded series of blocked document calls. */
    private fun <T> boundedSaf(action: () -> T?): T? {
        if (safWorker?.isAlive == true) return null
        val task = FutureTask { action() }
        safWorker = Thread(task, "smapi-document-read").apply { isDaemon = true; start() }
        return try { task.get(5, TimeUnit.SECONDS) } finally { task.cancel(true) }
    }

    private fun root(kind: ConsoleLogKind): LogWindow? = ConsoleLogFiles.decode(rootBytes(kind))

    private fun rootBytes(kind: ConsoleLogKind, upload: Boolean = false): ByteArray {
        require(!BuildConfig.CBNX_LAB && FileAccessDetector(context).isRootExplicitlyEnabled())
        val apk = context.applicationInfo.sourceDir
        require(apk.startsWith("/data/app/") && File(apk).isFile)
        val command = "CLASSPATH=" + RootShell.quote(apk) +
            " exec /system/bin/app_process /system/bin com.sdvsync.fileaccess.RootConsoleReadProcess" + " " + (if (upload) "upload-" else "") + kind.name.lowercase(java.util.Locale.ROOT)
        val process = ProcessBuilder("su", "-c", command).redirectError(File("/dev/null")).start()
        val task = FutureTask {
            process.inputStream.use { input ->
                val result = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    require(n > 0 && result.size() + n <= (if (upload) ConsoleLogFiles.MAX_UPLOAD_RESPONSE else ConsoleLogFiles.MAX_RESPONSE))
                    result.write(buffer, 0, n)
                }
                result.toByteArray()
            }
        }
        return try {
            process.outputStream.close()
            Thread(task, "smapi-root-read").apply { isDaemon = true; start() }
            val data = task.get(if (upload) 15 else 5, TimeUnit.SECONDS)
            require(process.waitFor(1, TimeUnit.SECONDS) && process.exitValue() == 0)
            data
        } finally { process.destroyForcibly(); task.cancel(true) }
    }
}
