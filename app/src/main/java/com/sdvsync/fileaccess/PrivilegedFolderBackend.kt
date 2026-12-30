package com.sdvsync.fileaccess

import android.content.Context
import android.os.ParcelFileDescriptor
import java.nio.file.Files
import com.sdvsync.BuildConfig
import com.sdvsync.mods.*
import com.sdvsync.mods.models.InstalledMod
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Bound to one authorized provider for the lifetime of an approval and its journal. */
internal class PrivilegedFolderBackend private constructor(
    private val context: Context, override val id: String
) : FolderTransactionBackend {
    companion object {
        fun candidates(context: Context): List<String> {
            if (BuildConfig.CBNX_LAB) return emptyList()
            val detector = FileAccessDetector(context)
            if (detector.getPreferredStrategy().equals("manual", true)) return emptyList()
            return buildList {
                if (ShizukuFileAccess.isAvailable()) add("SHIZUKU")
                if (detector.isRootExplicitlyEnabled()) add("ROOT")
            }
        }

        fun create(context: Context, id: String): PrivilegedFolderBackend {
            require(id in candidates(context)) { "Reviewed storage provider is not authorized or available" }
            return PrivilegedFolderBackend(context.applicationContext, id)
        }
    }

    private fun request(value: JSONObject): JSONObject {
        // Never silently fall back to another UID during commit or recovery.
        check(id in candidates(context)) { "Reviewed storage provider is no longer available" }
        val bytes = value.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size in 1..PrivilegedModFolderWorker.MAX_REQUEST)
        val reply = if (id == "SHIZUKU") shizukuRequest(bytes) else rootRequest(bytes)
        return PrivilegedModFolderWorker.unpack(reply).also { check(it.optBoolean("ok")) }
    }

    /** Large reviewed sets cross Binder only as app-opened file descriptors. */
    private fun shizukuRequest(bytes: ByteArray): ByteArray {
        val service = runBlocking { ShizukuFileAccess.localReadService() }
            ?: error("Shizuku folder service unavailable")
        val session = Files.createTempDirectory(context.cacheDir.toPath(), "folder-ipc-").toFile()
        val request = File(session, "request")
        val response = File(session, "response")
        try {
            DataOutputStream(request.outputStream().buffered()).use { stream ->
                stream.writeInt(bytes.size); stream.write(bytes)
            }
            val task = FutureTask<Unit> {
                ParcelFileDescriptor.open(request, ParcelFileDescriptor.MODE_READ_ONLY).use { input ->
                    ParcelFileDescriptor.open(response, ParcelFileDescriptor.MODE_CREATE or
                        ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY).use { output ->
                        service.transactModFoldersStream(input, output)
                    }
                }
            }
            Thread(task, "cinderbox-shizuku-folder").apply { isDaemon = true; start() }
            try { task.get(300, TimeUnit.SECONDS) } finally { task.cancel(true) }
            require(response.length() in 5..(4L + PrivilegedModFolderWorker.MAX_RESPONSE))
            return DataInputStream(response.inputStream().buffered()).use(::readResponse)
        } finally { session.deleteRecursively() }
    }

    private fun readResponse(stream: DataInputStream): ByteArray {
        val length = stream.readInt()
        require(length in 1..PrivilegedModFolderWorker.MAX_RESPONSE)
        val bytes = ByteArray(length).also { stream.readFully(it) }
        require(stream.read() == -1) { "Trailing folder response bytes" }
        return bytes
    }

    private fun rootRequest(bytes: ByteArray): ByteArray {
        // The installed APK is controlled by the Android package manager. No
        // operation, path, or byte payload is interpolated into this command.
        val apk = context.applicationInfo.sourceDir
        require(apk.startsWith("/data/app/") && File(apk).isFile)
        val command = "CLASSPATH=" + RootShell.quote(apk) +
            " exec /system/bin/app_process /system/bin com.sdvsync.fileaccess.RootModFolderProcess"
        val process = ProcessBuilder("su", "-c", command).redirectError(File("/dev/null")).start()
        val task = FutureTask<ByteArray> {
            DataOutputStream(process.outputStream).use { stream ->
                stream.writeInt(bytes.size); stream.write(bytes); stream.flush()
            }
            DataInputStream(process.inputStream).use(::readResponse)
        }
        return try {
            Thread(task, "cinderbox-root-folder").apply { isDaemon = true; start() }
            val result = task.get(300, TimeUnit.SECONDS)
            check(process.waitFor(5, TimeUnit.SECONDS) && process.exitValue() == 0)
            result
        } finally {
            // If the child survived the parent timeout, its cross-process lock
            // prevents concurrent recovery until it is no longer working.
            process.destroyForcibly()
            task.cancel(true)
        }
    }

    private fun plan(op: String, moves: List<ProfileFolderMove>, kind: BulkMoveKind): JSONObject =
        JSONObject().put("op", op).put("kind", kind.name).put("moves", JSONArray().apply {
            moves.forEach { put(JSONArray().put(it.from).put(it.to)) }
        })

    override fun rootIdentity(): Pair<String, String> =
        request(JSONObject().put("op", "root")).let { it.getString("root") to it.getString("key") }

    override fun review(moves: List<ProfileFolderMove>, kind: BulkMoveKind): FolderPhysicalReview =
        request(plan("review", moves, kind)).let {
            FolderPhysicalReview(it.getString("root"), it.getString("key"), it.getString("witness"),
                PrivilegedModFolderWorker.hashes(it),
                if (kind.profileRename) it.getJSONArray("manifestFingerprints").let { rows ->
                    require(rows.length() == moves.size)
                    (0 until rows.length()).map { index -> rows.getString(index).also { hash ->
                        require(hash.matches(Regex("[0-9a-f]{64}")))
                    } }
                } else emptyList())
        }

    override fun manifestFingerprints(paths: List<String>): List<String> =
        request(JSONObject().put("op", "manifest-fingerprints").put("paths", JSONArray(paths))).let {
            val rows = it.getJSONArray("manifestFingerprints")
            require(rows.length() == paths.size)
            (0 until rows.length()).map { index -> rows.getString(index).also { hash ->
                require(hash.matches(Regex("[0-9a-f]{64}")))
            } }
        }

    override fun validate(moves: List<ProfileFolderMove>, kind: BulkMoveKind) {
        request(plan("shape", moves, kind))
    }

    override fun commit(review: BulkFolderReview) {
        require(review.provider == id)
        request(plan("commit", review.moves, review.kind).put("key", checkNotNull(review.rootKey))
            .put("witness", review.rootWitness).put("hashes", JSONArray(review.sourceHashes)))
    }

    override fun rollback(moves: List<ProfileFolderMove>, hashes: List<String>,
                          kind: BulkMoveKind, rootKey: String): Boolean = runCatching {
        request(plan("rollback", moves, kind).put("key", rootKey)
            .put("witness", "0".repeat(64)).put("hashes", JSONArray(hashes)))
        true
    }.getOrDefault(false)

    override fun inventory(): OrganizationInventory {
        val json = request(JSONObject().put("op", "inventory"))
        val items = json.getJSONArray("mods")
        val categories = json.getJSONArray("categories")
        require(items.length() <= ModTreePaths.MAX_MOD_FOLDERS && categories.length() <= ModTreePaths.MAX_MOD_FOLDERS)
        val parser = ModManifestParser()
        val mods = (0 until items.length()).map { i ->
            val row = items.getJSONArray(i)
            val path = row.getString(0)
            require(ModTreePaths.valid(path))
            val manifest = requireNotNull(parser.parse(row.getString(1))) { "Invalid mod manifest; inspect health first" }
            InstalledMod(manifest, path, File(com.sdvsync.cinderbox.CinderboxPaths.MODS_DIR, path).absolutePath,
                !ModTreePaths.disabled(path) && !path.substringAfterLast('/').endsWith(".disabled"))
        }
        ModOrganization.validateInventory(mods)
        return OrganizationInventory((0 until categories.length()).map {
            categories.getString(it).also { path -> require(ModTreePaths.valid(path)) }
        }, mods.sortedBy { it.manifest.name.lowercase(java.util.Locale.ROOT) }, false, id)
    }
}
