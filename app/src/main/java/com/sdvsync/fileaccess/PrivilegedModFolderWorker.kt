package com.sdvsync.fileaccess

import com.sdvsync.util.JsonText

import com.sdvsync.BuildConfig
import com.sdvsync.local.PlatformStoragePaths
import com.sdvsync.mods.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Same physical engine as direct organization, running as shell/root. The
 * app-local journal is never handed to a privileged process. Only fixed Mods
 * paths, typed operations, and bounded byte witnesses cross the boundary.
 */
internal object PrivilegedModFolderWorker {
    const val LEGACY_MAX_REQUEST = 256 * 1024
    const val LEGACY_MAX_RESPONSE = 384 * 1024
    const val MAX_REQUEST = 32 * 1024 * 1024
    const val MAX_RESPONSE = 16 * 1024 * 1024
    const val MAX_INFLATED = 48 * 1024 * 1024
    private const val MAX_MANIFEST_TOTAL = ArchiveWire.MAX_MANIFEST_BYTES
    private val lock = Any()
    private val root get() = PrivilegedLocalRead.target("MODS", "")

    fun moves(json: JSONObject): List<ProfileFolderMove> {
        val array = json.getJSONArray("moves")
        require(array.length() in 1..ModTreePaths.MAX_MOD_FOLDERS)
        return (0 until array.length()).map { i ->
            val move = array.getJSONArray(i)
            require(move.length() == 2)
            ProfileFolderMove(move.getString(0), move.getString(1))
        }
    }

    fun hashes(json: JSONObject): List<String> {
        val array = json.getJSONArray("hashes")
        require(array.length() in 1..ModTreePaths.MAX_MOD_FOLDERS)
        return (0 until array.length()).map { array.getString(it).also(::requireHash) }
    }

    private fun requireHash(value: String) {
        require(value.length == 64 && value.all { it in "0123456789abcdef" })
    }

    fun pack(json: JSONObject): ByteArray {
        val bytes = json.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_INFLATED)
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(bytes) }
        return output.toByteArray().also { require(it.size <= MAX_RESPONSE) }
    }

    fun unpack(bytes: ByteArray): JSONObject {
        require(bytes.size in 1..MAX_RESPONSE)
        return GZIPInputStream(ByteArrayInputStream(bytes)).use { stream ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                require(n > 0 && output.size() + n <= MAX_INFLATED)
                output.write(buffer, 0, n)
            }
            JSONObject(JsonText.comments(output.toString("UTF-8")))
        }
    }

    /** Length-framed FD transport; reject a partial/oversized request before mutation. */
    internal fun readFramedRequest(input: DataInputStream): ByteArray {
        val length = input.readInt()
        require(length in 1..MAX_REQUEST)
        val request = ByteArray(length).also { input.readFully(it) }
        require(input.read() == -1) { "Trailing folder request bytes" }
        return request
    }

    fun executeFramed(input: DataInputStream, output: DataOutputStream) {
        val response = execute(readFramedRequest(input))
        output.writeInt(response.size)
        output.write(response)
        output.flush()
    }

    fun execute(request: ByteArray): ByteArray = synchronized(lock) {
        require(!BuildConfig.CBNX_LAB && android.os.Process.myUid() in setOf(0, 2000))
        require(request.size in 1..MAX_REQUEST)
        val json = JSONObject(JsonText.comments(request.toString(Charsets.UTF_8)))
        val folder = root
        require(PlatformStoragePaths.inspect(folder).safe && folder.isDirectory)
        fun perform(): ByteArray {
            val engine = ModBulkTransaction(File("/dev/null"), folder)
            val identity = engine.physicalRootIdentity()
            require(identity.second.isNotBlank()) { "Root identity unavailable" }
            val reply = when (json.getString("op")) {
                "root" -> JSONObject().put("root", identity.first).put("key", identity.second)
                "inventory" -> inventory(folder)
                "manifest-fingerprints" -> {
                    val rows = json.getJSONArray("paths")
                    require(rows.length() in 1..ModTreePaths.MAX_MOD_FOLDERS)
                    JSONObject().put("manifestFingerprints", JSONArray(engine.physicalManifestFingerprints(
                        (0 until rows.length()).map { rows.getString(it) })))
                }
                "shape" -> {
                    engine.physicalValidate(moves(json), BulkMoveKind.valueOf(json.getString("kind")))
                    JSONObject()
                }
                "review" -> {
                    val physical = engine.physicalReview(moves(json), BulkMoveKind.valueOf(json.getString("kind")))
                    JSONObject().put("root", physical.root).put("key", physical.rootKey)
                        .put("witness", physical.witness).put("hashes", JSONArray(physical.hashes))
                        .put("manifestFingerprints", JSONArray(physical.manifestFingerprints))
                }
                "commit", "rollback" -> {
                    val kind = BulkMoveKind.valueOf(json.getString("kind"))
                    val moves = moves(json)
                    val hashes = hashes(json)
                    require(moves.size == hashes.size && json.getString("key") == identity.second)
                    val witness = json.getString("witness").also(::requireHash)
                    // Existing direct-only fixture toggles can rename synthetic
                    // folders without manifests. Privileged real writes cannot.
                    if (kind == BulkMoveKind.TOGGLE) for (move in moves) {
                        val from = ModTreePaths.resolve(folder, move.from)
                        val to = ModTreePaths.resolve(folder, move.to)
                        val present = if (Files.isDirectory(from.toPath(), NOFOLLOW_LINKS)) from else to
                        require(Files.isRegularFile(File(present, "manifest.json").toPath(), NOFOLLOW_LINKS))
                    }
                    if (json.getString("op") == "commit") {
                        engine.physicalCommit(BulkFolderReview("worker", "0".repeat(64), witness, moves,
                            hashes, kind, rootKey = identity.second))
                    } else check(engine.physicalRollback(moves, hashes, kind, identity.second)) {
                        "Rollback could not be proven"
                    }
                    JSONObject()
                }
                else -> error("Unknown folder transaction operation")
            }
            return pack(reply.put("ok", true))
        }
        val op = json.getString("op")
        if (op != "commit" && op != "rollback") return@synchronized perform()
        // Cross-process lock only for mutations, never create files on read-only review.
        // A worker that outlives the root client timeout holds this until it exits.
        withMutationLock(folder) { perform() }
    }

    internal fun <T> withMutationLock(folder: File, body: () -> T): T {
        val lockFile = File(folder.parentFile, ".cinderbox-companion-folder.lock")
        require(PlatformStoragePaths.inspect(lockFile).safe)
        return FileChannel.open(lockFile.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE, NOFOLLOW_LINKS).use { channel ->
            require(Files.isRegularFile(lockFile.toPath(), NOFOLLOW_LINKS) && channel.size() == 0L)
            val held = channel.tryLock() ?: error("Folder transaction worker busy")
            held.use {
                requireGameNotRunning()
                body()
            }
        }
    }

    /** Privileged process rechecks both game package names immediately before touching folders. */
    internal fun requireGameNotRunning() {
        val process = ProcessBuilder("/system/bin/ps", "-A", "-o", "NAME")
            .redirectError(File("/dev/null")).start()
        val task = java.util.concurrent.FutureTask<String> {
            process.inputStream.use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    require(n > 0 && output.size() + n <= 1024 * 1024)
                    output.write(buffer, 0, n)
                }
                output.toString("UTF-8")
            }
        }
        try {
            Thread(task, "cinderbox-folder-game-check").apply { isDaemon = true; start() }
            val names = task.get(5, java.util.concurrent.TimeUnit.SECONDS)
            require(process.waitFor(1, java.util.concurrent.TimeUnit.SECONDS) && process.exitValue() == 0)
            require(names.lineSequence().none { line ->
                val name = line.trim()
                listOf("com.game.cinderbox", "com.chucklefish.stardewvalley").any {
                    name == it || name.startsWith("$it:")
                }
            }) { "Game is running" }
        } finally {
            process.destroyForcibly()
            task.cancel(true)
        }
    }

    private fun inventory(folder: File): JSONObject {
        val folders = ModTreePaths.manifests(folder)
        require(folders.size <= ModTreePaths.MAX_MOD_FOLDERS)
        val categories = ModTreePaths.categories(folder)
        require(categories.size <= ModTreePaths.MAX_MOD_FOLDERS)
        var bytes = 0L
        val items = JSONArray()
        for (mod in folders) {
            val relative = ModTreePaths.relative(folder, mod)
            val manifest = PrivilegedLocalRead.manifest("MODS", "$relative/manifest.json")
            bytes += manifest.size
            require(bytes <= MAX_MANIFEST_TOTAL)
            val raw = manifest.toString(Charsets.UTF_8)
            require('\uFFFD' !in raw && '\u0000' !in raw)
            items.put(JSONArray().put(relative).put(raw))
        }
        return JSONObject().put("categories", JSONArray(categories)).put("mods", items)
    }
}
