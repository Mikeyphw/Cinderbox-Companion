package com.sdvsync.fileaccess

import android.content.Context
import android.os.ParcelFileDescriptor
import com.sdvsync.mods.*
import kotlinx.coroutines.runBlocking
import java.io.*
import java.nio.file.Files
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

/** Provider-pinned archive transport using file descriptors, never arbitrary paths
 * to a privileged service. Large payloads are streamed, not placed in Binder parcels. */
internal class PrivilegedArchiveBackend(private val context: Context, override val id: String) : BatchPhysicalBackend {
    init { require(id in PrivilegedFolderBackend.candidates(context)) }

    private fun <T> request(op: String, write: (DataOutputStream) -> Unit = {},
                            read: (DataInputStream, File) -> T): T {
        check(id in PrivilegedFolderBackend.candidates(context)) { "Reviewed archive provider is unavailable" }
        val session = Files.createTempDirectory(context.cacheDir.toPath(), "archive-ipc-").toFile()
        val request = File(session, "request"); val response = File(session, "response")
        try {
            DataOutputStream(request.outputStream().buffered()).use {
                it.writeInt(ArchiveWire.MAGIC); it.writeUTF(op); write(it)
            }
            require(request.length() in 1..ArchiveWire.MAX_WIRE)
            if (id == "SHIZUKU") {
                val service = runBlocking { ShizukuFileAccess.localReadService() } ?: error("Shizuku archive service unavailable")
                val task = FutureTask<Unit> {
                    ParcelFileDescriptor.open(request, ParcelFileDescriptor.MODE_READ_ONLY).use { incoming ->
                        ParcelFileDescriptor.open(response, ParcelFileDescriptor.MODE_CREATE or
                            ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY).use { outgoing ->
                            service.transactModArchive(incoming, outgoing)
                        }
                    }
                }
                Thread(task, "cinderbox-shizuku-archive").apply { isDaemon = true; start() }
                try { task.get(300, TimeUnit.SECONDS) } finally { task.cancel(true) }
            } else {
                val apk = context.applicationInfo.sourceDir
                require(apk.startsWith("/data/app/") && File(apk).isFile)
                val command = "CLASSPATH=" + RootShell.quote(apk) +
                    " exec /system/bin/app_process /system/bin com.sdvsync.fileaccess.RootModArchiveProcess"
                // ProcessBuilder opens these files as the app before exec; su only receives descriptors.
                val process = ProcessBuilder("su", "-c", command).redirectInput(request)
                    .redirectOutput(response).redirectError(File("/dev/null")).start()
                try {
                    check(process.waitFor(300, TimeUnit.SECONDS) && process.exitValue() == 0) { "Root archive operation refused or timed out" }
                } finally { process.destroyForcibly() }
            }
            require(response.length() in 4..ArchiveWire.MAX_WIRE)
            return DataInputStream(response.inputStream().buffered()).use {
                require(it.readInt() == ArchiveWire.MAGIC) { "Unknown archive worker response" }
                val result = read(it, session)
                ArchiveWire.requireEnd(it)
                result
            }
        } finally { session.deleteRecursively() }
    }

    override fun rootIdentity(): BatchRoot = request("identity") { input, _ -> ArchiveWire.readRoot(input) }
    fun reviewManifests(): List<ArchiveWire.ManifestRow> = request("inventory") { input, _ -> readManifestRows(input) }

    fun displayInventory(): Pair<List<ArchiveWire.ManifestRow>, Set<String>> = request("display-inventory") { input, _ ->
        val rows = readManifestRows(input)
        val categories = List(input.readInt().also { require(it in 0..250000) }) {
            input.readUTF().also { require(ModTreePaths.valid(it)) }
        }.toSet()
        rows to categories
    }

    /** Send only evidence from the same bound display image; paths are validated
     * and the worker independently discovers physical boundaries. */
    fun reconcileDisplayInventory(rootPath: String, prior: InventoryImage?, force: Boolean, audits: Set<String>): DirectInventoryObservation.Observation {
        val old = prior?.records.orEmpty().associateBy { it.mod.folderName }
        return request("reconcile-display", { output ->
            output.writeBoolean(force)
            val known = old.values.filter { it.evidence != null }
            output.writeInt(known.size.also { require(it <= ArchiveWire.MAX_MANIFESTS) })
            known.forEach { record ->
                output.writeUTF(ArchiveWire.path(record.mod.folderName))
                ArchiveWire.writeEvidence(output, requireNotNull(record.evidence))
            }
            output.writeInt(audits.size.also { require(it <= InventoryReconcilePolicy.AUDIT_BATCH) })
            audits.forEach { output.writeUTF(ArchiveWire.path(it)) }
        }) { input, _ ->
            var reads = 0; var reused = 0; var bytes = 0L; var readBytes = 0L
            val seen = hashSetOf<String>()
            val parser = ModManifestParser()
            val rows = List(input.readInt().also { require(it in 0..ArchiveWire.MAX_MANIFESTS) }) {
                val path = ArchiveWire.path(input.readUTF())
                require(seen.add(path))
                val evidence = ArchiveWire.readEvidence(input)
                bytes += evidence.size
                require(bytes <= ArchiveWire.MAX_MANIFEST_BYTES)
                val installedAt = input.readLong()
                val config = when (input.readByte().toInt()) { 1 -> true; 0 -> false; -1 -> null; else -> error("Invalid config observation") }
                val manifest = if (input.readBoolean()) {
                    reads++; readBytes += evidence.size
                    parser.parse(ArchiveWire.readText(input))
                } else {
                    val remembered = requireNotNull(old[path])
                    require(!force && path !in audits && evidence.reusable && remembered.evidence == evidence)
                    reused++
                    remembered.mod.manifest
                }
                manifest?.let {
                    val folder = File(rootPath, path)
                    InventoryRecord(com.sdvsync.mods.models.InstalledMod(it, path, folder.absolutePath,
                        !ModTreePaths.disabled(path) && !folder.name.endsWith(".disabled"), installedAt, hasConfig = config), evidence)
                }
            }.filterNotNull()
            val categories = List(input.readInt().also { require(it in 0..250000) }) { ArchiveWire.path(input.readUTF()) }.toSet()
            DirectInventoryObservation.Observation(rows, reads, reused, categories, manifestReadBytes = readBytes)
        }
    }

    private fun readManifestRows(input: DataInputStream): List<ArchiveWire.ManifestRow> {
        var bytes = 0L
        return List(input.readInt().also { require(it in 0..ArchiveWire.MAX_MANIFESTS) }) {
            val path = input.readUTF().also { require(it.length <= 2048) }
            val valid = input.readBoolean(); val text = ArchiveWire.readText(input)
            bytes += text.toByteArray(Charsets.UTF_8).size; require(bytes <= ArchiveWire.MAX_MANIFEST_BYTES)
            val config = when (input.readByte().toInt()) { 1 -> true; 0 -> false; -1 -> null; else -> error("Unknown config observation") }
            ArchiveWire.ManifestRow(path, valid, text, config)
        }
    }
    fun category(category: String): String = request("category", { it.writeUTF(category) }) { input, _ ->
        input.readUTF().also { require(it == category || category.isBlank() && it.isEmpty()) }
    }
    fun inspect(name: String): ArchiveWire.Target = request("inspect", { it.writeUTF(ArchiveWire.path(name)) }) { input, _ ->
        val exists = input.readBoolean()
        val nodes = if (exists) List(input.readInt().also { require(it in 1..ArchiveWire.MAX_ENTRIES) }) {
            ArchiveWire.Node(ArchiveWire.path(input.readUTF()), input.readBoolean())
        } else emptyList()
        ArchiveWire.Target(exists, nodes)
    }
    override fun destinationFingerprint(names: List<String>): String = request("fingerprint", { out ->
        require(names.size in 1..256 && ModTreePaths.disjoint(names)); out.writeInt(names.size)
        names.forEach { out.writeUTF(ArchiveWire.path(it)) }
    }) { input, _ -> ArchiveWire.hash(input.readUTF()) }

    override fun prepare(id: String, entries: List<BatchModEntry>, snapshot: (BatchSnapshotSource) -> Unit,
                         expectedExistingDigest: String?): BatchPhysicalPlan {
        val root = rootIdentity()
        var prepared: BatchPhysicalPlan? = null
        try {
            val exact = entries.any { it.exactSourceHash != null }
            require(!exact || entries.size == 1 && entries.single().exactSourceHash != null)
            return request(if (exact) "prepare-restore" else "prepare", { out ->
                require(ArchiveWire.validId(id)); out.writeUTF(id); ArchiveWire.writeRoot(out, root)
                out.writeUTF(ArchiveWire.hash(requireNotNull(expectedExistingDigest)))
                require(entries.size in 1..256); out.writeInt(entries.size)
                val budget = if (exact) ArchiveWire.Budget(ArchiveWire.MAX_EXPORT) else ArchiveWire.Budget(ArchiveWire.MAX_UPLOAD, 128L * 1024 * 1024)
                for (entry in entries) {
                    out.writeUTF(ArchiveWire.path(entry.targetName)); out.writeUTF(entry.mode.name)
                    if (exact) out.writeUTF(ArchiveWire.hash(requireNotNull(entry.exactSourceHash)))
                    ArchiveWire.writeTree(out, entry.sourceFolder, budget)
                }
            }) { input, session ->
                val exports = mutableMapOf<Int, File>(); val budget = ArchiveWire.Budget(ArchiveWire.MAX_EXPORT)
                while (true) {
                    val index = input.readInt(); if (index == -1) break
                    require(index in entries.indices && index !in exports)
                    val destination = File(session, "snapshot-$index")
                    ArchiveWire.readTree(input, destination, budget); exports[index] = destination
                }
                val plan = ArchiveWire.readPlan(input)
                require(plan.id == id && plan.root == root && plan.steps.map { it.name } == entries.map { it.targetName })
                require(exports.keys == plan.steps.indices.filter { plan.steps[it].hadOriginal }.toSet())
                ArchiveWire.requireEnd(input)
                prepared = plan
                for ((index, files) in exports) {
                    val step = plan.steps[index]
                    snapshot(BatchSnapshotSource(step.name, files, step.oldHash))
                }
                plan
            }
        } catch (failure: Exception) {
            // No live commit was requested. Only clean known untouched staged content.
            prepared?.let { runCatching { cleanup(it) } }
            throw failure
        }
    }
    override fun exportSnapshot(name: String, expectedDigest: String, consume: (BatchSnapshotSource) -> Unit) {
        val root = rootIdentity()
        request("export-snapshot", { out ->
            ArchiveWire.writeRoot(out, root); out.writeUTF(ArchiveWire.path(name))
            out.writeUTF(ArchiveWire.hash(expectedDigest))
        }) { input, session ->
            val hash = ArchiveWire.hash(input.readUTF())
            val folder = File(session, "export")
            ArchiveWire.readTree(input, folder, ArchiveWire.Budget(ArchiveWire.MAX_EXPORT))
            require(input.readBoolean()); ArchiveWire.requireEnd(input)
            check(DirectBatchPhysicalBackend(folder).treeHash(folder) == hash) { "Export checksum mismatch" }
            consume(BatchSnapshotSource(name, folder, hash))
        }
    }

    fun readConfig(name: String, uid: String, version: String): ByteArray? =
        request("read-config", { out ->
            out.writeUTF(ArchiveWire.path(name)); out.writeUTF(uid); out.writeUTF(version)
        }) { input, _ ->
            if (!input.readBoolean()) null
            else ByteArray(input.readInt().also { require(it in 0..1_048_576) }).also { input.readFully(it) }
        }

    override fun prepareRemoval(id: String, name: String, snapshot: (BatchSnapshotSource) -> Unit,
                                expectedExistingDigest: String): BatchPhysicalPlan {
        val root = rootIdentity()
        var prepared: BatchPhysicalPlan? = null
        try {
            return request("prepare-remove", { out ->
                require(ArchiveWire.validId(id)); out.writeUTF(id); ArchiveWire.writeRoot(out, root)
                out.writeUTF(ArchiveWire.hash(expectedExistingDigest)); out.writeUTF(ArchiveWire.path(name))
            }) { input, session ->
                require(input.readInt() == 0)
                val export = File(session, "snapshot-0")
                ArchiveWire.readTree(input, export, ArchiveWire.Budget(ArchiveWire.MAX_EXPORT))
                require(input.readInt() == -1)
                val plan = ArchiveWire.readPlan(input)
                val step = plan.steps.single()
                require(plan.id == id && plan.root == root && step.name == name && step.removal && step.hadOriginal)
                ArchiveWire.requireEnd(input)
                prepared = plan
                snapshot(BatchSnapshotSource(name, export, step.oldHash))
                plan
            }
        } catch (failure: Exception) {
            prepared?.let { runCatching { cleanup(it) } }
            throw failure
        }
    }
    private fun action(op: String, plan: BatchPhysicalPlan) = request(op, { ArchiveWire.writePlan(it, plan) }) { input, _ ->
        check(input.readBoolean())
    }
    override fun commit(plan: BatchPhysicalPlan, afterStep: (Int) -> Unit) {
        action("commit", plan)
        plan.steps.indices.forEach(afterStep)
    }
    override fun rollback(plan: BatchPhysicalPlan): Boolean = runCatching { action("rollback", plan); true }.getOrDefault(false)
    override fun cleanup(plan: BatchPhysicalPlan) { action("cleanup", plan) }
}
