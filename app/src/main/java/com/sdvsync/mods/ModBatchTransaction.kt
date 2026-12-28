package com.sdvsync.mods

import java.io.File
import com.sdvsync.local.PlatformStoragePaths
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Properties
import java.util.UUID

/** A validated extracted mod folder, destined for exactly one validated Mods-relative folder. */
internal data class BatchModEntry(val targetName: String, val sourceFolder: File,
                                  val mode: ModReplacementMode = ModReplacementMode.CLEAN_REPLACE,
                                  val exactSourceHash: String? = null)

/** A physical plan contains only validated relative names and byte witnesses. */
internal data class BatchStep(val name: String, val hadOriginal: Boolean, val oldHash: String,
                              val newHash: String) { val removal get() = newHash == "REMOVE" }
internal data class BatchSnapshotSource(val name: String, val files: File, val expectedHash: String)
internal data class BatchRoot(val canonicalPath: String, val key: String)
internal data class BatchPhysicalPlan(val id: String, val root: BatchRoot, val steps: List<BatchStep>)

/**
 * The app owns approval and journal publication. A backend owns the fixed Mods
 * filesystem. No journal/private path is handed to a privileged worker.
 * A remote implementation must export verified original bytes for the snapshot
 * callback and implement the same bounded prepare/commit/rollback contract.
 */
internal interface BatchPhysicalBackend {
    val id: String
    fun rootIdentity(): BatchRoot
    fun reviewIdentity(): BatchRoot = rootIdentity()
    fun destinationFingerprint(names: List<String>): String
    fun prepare(id: String, entries: List<BatchModEntry>, snapshot: (BatchSnapshotSource) -> Unit,
                expectedExistingDigest: String?): BatchPhysicalPlan
    /** Export only the approved complete tree, then invoke the private snapshot consumer. */
    fun exportSnapshot(name: String, expectedDigest: String, consume: (BatchSnapshotSource) -> Unit)
    fun prepareRemoval(id: String, name: String, snapshot: (BatchSnapshotSource) -> Unit,
                       expectedExistingDigest: String): BatchPhysicalPlan
    fun commit(plan: BatchPhysicalPlan, afterStep: (Int) -> Unit)
    fun rollback(plan: BatchPhysicalPlan): Boolean
    fun cleanup(plan: BatchPhysicalPlan)
}

/** Direct implementation, shared physical protocol reference for privileged backends. */
internal class DirectBatchPhysicalBackend(private val modsDir: File, private val hashLimit: Long = Long.MAX_VALUE) : BatchPhysicalBackend {
    override val id = "DIRECT"
    private enum class State { UNTOUCHED, HELD, PUBLISHED, ABSENT, ADDED, REMOVAL_READY, REMOVED }

    private fun exists(file: File): Boolean {
        val path = file.toPath()
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return true
        check(Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) { "Cannot establish mod folder state" }
        return false
    }
    override fun rootIdentity(): BatchRoot {
        safeRoot()
        require(modsDir.isDirectory && !Files.isSymbolicLink(modsDir.toPath())) { "Mods root unavailable" }
        val attrs = Files.readAttributes(modsDir.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        val key = requireNotNull(attrs.fileKey()) { "Mods root identity unavailable" }.toString()
        require(key.isNotBlank() && key.length <= 1024)
        return BatchRoot(modsDir.canonicalPath, key)
    }
    override fun reviewIdentity(): BatchRoot {
        safeRoot()
        if (!exists(modsDir)) {
            require(modsDir.parentFile?.let { it.isDirectory && it.canWrite() } == true) {
                "Cannot create Mods directory with direct storage access"
            }
            return BatchRoot(modsDir.canonicalPath, "ABSENT")
        }
        require(modsDir.canRead() && modsDir.canWrite() && modsDir.listFiles() != null) {
            "Archive installation requires direct read/write access; choose an authorized archive storage provider"
        }
        return rootIdentity()
    }
    private fun safeRoot() {
        require(PlatformStoragePaths.inspect(modsDir).safe) { "Mods path contains an unsafe symbolic link" }
        require(!exists(modsDir) || modsDir.isDirectory) { "Mods folder unavailable" }
    }
    private fun safeName(name: String): File {
        safeRoot()
        return ModTreePaths.resolve(modsDir, name)
    }
    private fun cleanTree(directory: File) {
        require(directory.isDirectory && !Files.isSymbolicLink(directory.toPath())) { "Unsafe mod tree" }
        var entries = 0
        directory.walkTopDown().onEnter { folder ->
            require(!Files.isSymbolicLink(folder.toPath())) { "Symlink in mod tree" }
            val names = requireNotNull(folder.listFiles()).map { it.name.lowercase(java.util.Locale.ROOT) }
            require(names.size == names.distinct().size) { "Case-ambiguous mod tree" }
            true
        }.onFail { _, _ -> error("Unreadable mod tree") }.forEach {
            require(++entries <= 250_000 && it.relativeTo(directory).invariantSeparatorsPath.split('/').size <= 48) {
                "Mod tree exceeds scan limit"
            }
            require(!Files.isSymbolicLink(it.toPath()) && (it.isFile || it.isDirectory)) { "Symlink in mod tree or special entry" }
        }
    }
    /** Never turn a directory into a file, or silently discard a conflicting case alias. */
    internal fun validateMergeShape(existing: File, source: File) {
        cleanTree(existing)
        cleanTree(source)
        source.walkTopDown().filter { it != source }.forEach { file ->
            val relative = file.relativeTo(source).invariantSeparatorsPath
            var target = existing
            for (segment in relative.split('/')) {
                if (target.isDirectory) {
                    val matches = requireNotNull(target.listFiles()).filter { it.name.equals(segment, true) }
                    require(matches.size <= 1 && (matches.isEmpty() || matches.single().name == segment)) {
                        "Merge has a case-conflicting path"
                    }
                }
                target = File(target, segment)
            }
            require(!exists(target) || file.isDirectory == target.isDirectory) {
                "Merge has a file/folder conflict; choose clean replacement"
            }
        }
    }

    /** Content and path fingerprint; reject an edited mod rather than delete someone else's data. */
    internal fun treeHash(folder: File): String {
        cleanTree(folder)
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        val files = folder.walkTopDown().filter { it != folder }.toList().sortedBy {
            it.relativeTo(folder).invariantSeparatorsPath
        }
        for (file in files) {
            val name = file.relativeTo(folder).invariantSeparatorsPath.toByteArray(Charsets.UTF_8)
            digest.update(name.size.toString().toByteArray(Charsets.US_ASCII)); digest.update(0)
            digest.update(name); digest.update(0)
            digest.update(if (file.isDirectory) 1 else 2)
            if (file.isFile) file.inputStream().buffered().use { stream ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    require(n <= hashLimit - bytes) { "Mod hash exceeds transport budget" }
                    bytes += n
                    digest.update(buffer, 0, n)
                }
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    /** Bind approvals to the actual installed bytes, not only ZIP bytes and file counts. */
    override fun destinationFingerprint(names: List<String>): String {
        val md = MessageDigest.getInstance("SHA-256")
        for (name in names.sorted()) {
            val target = safeName(name)
            val value = when {
                !exists(target) -> "absent"
                target.isDirectory -> treeHash(target)
                else -> error("Conflicting mod destination")
            }
            md.update(name.toByteArray(Charsets.UTF_8))
            md.update(0)
            md.update(value.toByteArray(Charsets.US_ASCII))
            md.update(0)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
    private fun stageFolder(work: File, i: Int) = File(work, "incoming/$i")
    private fun originalFolder(work: File, i: Int) = File(work, "original/$i")
    private fun workspace(plan: BatchPhysicalPlan): File {
        require(rootIdentity() == plan.root) { "Mods root changed" }
        require(validBatchId(plan.id)) { "Invalid batch workspace" }
        val work = File(modsDir, ".m9-batch-${plan.id}")
        require(work.isDirectory && !Files.isSymbolicLink(work.toPath()) &&
            work.canonicalFile.parentFile == modsDir.canonicalFile) { "Batch workspace unavailable" }
        for (name in listOf("incoming", "original")) {
            val dir = File(work, name)
            require(!exists(dir) || (dir.isDirectory && !Files.isSymbolicLink(dir.toPath()))) {
                "Unsafe batch workspace directory"
            }
        }
        return work
    }
    private fun state(plan: BatchPhysicalPlan, i: Int): State? {
        val step = plan.steps[i]
        val target = runCatching { safeName(step.name) }.getOrElse { return null }
        val incoming = stageFolder(workspace(plan), i)
        val held = originalFolder(workspace(plan), i)
        val t = exists(target); val n = exists(incoming); val h = exists(held)
        if ((t && !target.isDirectory) || (n && !incoming.isDirectory) ||
            (h && !held.isDirectory)) return null
        val hashesMatch = runCatching {
            if (n && treeHash(incoming) != step.newHash) return null
            if (h && (!step.hadOriginal || treeHash(held) != step.oldHash)) return null
            true
        }.getOrElse { return null }
        if (!hashesMatch) return null
        if (step.removal) return when {
            !step.hadOriginal || n -> null
            t && !h && treeHash(target) == step.oldHash -> State.REMOVAL_READY
            !t && h -> State.REMOVED
            else -> null
        }
        if (step.hadOriginal) {
            return when {
                t && n && !h && treeHash(target) == step.oldHash -> State.UNTOUCHED
                !t && n && h -> State.HELD
                t && !n && h && treeHash(target) == step.newHash -> State.PUBLISHED
                else -> null
            }
        }
        return when {
            !t && n && !h -> State.ABSENT
            t && !n && !h && treeHash(target) == step.newHash -> State.ADDED
            else -> null
        }
    }
    /** Recovery is idempotent across further process deaths during rollback. */
    override fun rollback(plan: BatchPhysicalPlan): Boolean {
        return runCatching {
            val work = workspace(plan)
            val states = plan.steps.indices.map { state(plan, it) ?: return false }
            for (i in plan.steps.indices.reversed()) {
                val step = plan.steps[i]
                val target = safeName(step.name)
                val incoming = stageFolder(work, i)
                val held = originalFolder(work, i)
                when (states[i]) {
                    State.PUBLISHED -> {
                        if (!target.renameTo(incoming) || !held.renameTo(target)) return false
                    }
                    State.HELD, State.REMOVED -> if (!held.renameTo(target)) return false
                    State.ADDED -> if (!target.renameTo(incoming)) return false
                    State.UNTOUCHED, State.ABSENT, State.REMOVAL_READY -> Unit
                }
            }
            plan.steps.indices.all { state(plan, it) in setOf(State.UNTOUCHED, State.ABSENT, State.REMOVAL_READY) }
        }.getOrDefault(false)
    }

    override fun prepare(id: String, entries: List<BatchModEntry>, snapshot: (BatchSnapshotSource) -> Unit,
                         expectedExistingDigest: String?): BatchPhysicalPlan {
        require(validBatchId(id))
        require(entries.isNotEmpty() && entries.size <= 256) { "Invalid mod batch size" }
        // Unknown/permission denied is not equivalent to a missing root.
        safeRoot()
        check(modsDir.isDirectory || (!exists(modsDir) && modsDir.mkdirs())) { "Mods destination inaccessible" }
        val identity = rootIdentity()
        val names = entries.map { it.targetName.lowercase(java.util.Locale.ROOT) }
        require(ModTreePaths.disjoint(names)) { "Duplicate or overlapping mod destination folders" }
        if (expectedExistingDigest != null) check(
            destinationFingerprint(entries.map { it.targetName }) == expectedExistingDigest
        ) { "Installed mod files changed after approval" }
        val targets = entries.map { entry ->
            val target = safeName(entry.targetName)
            check(!exists(target) || target.isDirectory) { "Existing mod target is not a directory" }
            if (exists(target)) cleanTree(target)
            cleanTree(entry.sourceFolder)
            target
        }
        val workspace = File(modsDir, ".m9-batch-$id")
        check(workspace.mkdir()) { "Cannot create mod batch workspace" }
        try {
            val steps = entries.mapIndexed { i, entry ->
                val incoming = stageFolder(workspace, i)
                check(incoming.parentFile.mkdirs() || incoming.parentFile.isDirectory)
                val existing = targets[i]
                val had = exists(existing)
                val originalHash = if (had) treeHash(existing) else ""
                cleanTree(entry.sourceFolder)
                if (had && entry.mode == ModReplacementMode.MERGE_FILES) {
                    validateMergeShape(existing, entry.sourceFolder)
                    check(existing.copyRecursively(incoming, overwrite = false)) { "Failed to stage original mod" }
                    check(treeHash(incoming) == originalHash) { "Original changed while staging merge" }
                    check(entry.sourceFolder.copyRecursively(incoming, overwrite = true)) { "Failed to stage merged mod" }
                } else {
                    check(entry.sourceFolder.copyRecursively(incoming, overwrite = false)) { "Failed to stage mod" }
                }
                cleanTree(incoming)
                if (had) {
                    val config = File(existing, "config.json")
                    if (entry.exactSourceHash == null && config.isFile) {
                        require(!Files.isSymbolicLink(config.toPath())) { "Unsafe mod config file" }
                        config.copyTo(File(incoming, "config.json"), overwrite = true)
                    }
                    snapshot(BatchSnapshotSource(entry.targetName, existing, originalHash)) // Retain verified bytes before mutation.
                    check(treeHash(existing) == originalHash) { "Existing mod changed during snapshot" }
                }
                val stagedHash = treeHash(incoming)
                entry.exactSourceHash?.let {
                    check(entry.mode == ModReplacementMode.CLEAN_REPLACE && validBatchHash(it) &&
                        treeHash(entry.sourceFolder) == it && stagedHash == it) { "Reviewed restore bytes changed" }
                }
                BatchStep(entry.targetName, had, originalHash, stagedHash)
            }
            if (expectedExistingDigest != null) check(
                destinationFingerprint(entries.map { it.targetName }) == expectedExistingDigest
            ) { "Installed mod files changed while staging; review again" }
            check(rootIdentity() == identity) { "Mods root changed while staging" }
            return BatchPhysicalPlan(id, identity, steps)
        } catch (failure: Exception) {
            // No approved live rename has taken place. Leave unknown workspace
            // content alone when its root or shape cannot be proven.
            if (runCatching { rootIdentity() == identity && !Files.isSymbolicLink(workspace.toPath()) }.getOrDefault(false))
                runCatching { cleanTree(workspace); workspace.deleteRecursively() }
            throw failure
        }
    }

    override fun exportSnapshot(name: String, expectedDigest: String, consume: (BatchSnapshotSource) -> Unit) {
        val identity = rootIdentity()
        val target = safeName(name)
        require(File(target, "manifest.json").isFile)
        check(destinationFingerprint(listOf(name)) == expectedDigest) { "Mod changed since review" }
        val hash = treeHash(target)
        consume(BatchSnapshotSource(name, target, hash))
        check(rootIdentity() == identity && treeHash(target) == hash &&
            destinationFingerprint(listOf(name)) == expectedDigest) { "Mod changed while exporting" }
    }

    override fun prepareRemoval(id: String, name: String, snapshot: (BatchSnapshotSource) -> Unit,
                                expectedExistingDigest: String): BatchPhysicalPlan {
        require(validBatchId(id))
        val identity = rootIdentity()
        val target = safeName(name)
        require(target.isDirectory && File(target, "manifest.json").isFile) { "Not an installed mod" }
        check(destinationFingerprint(listOf(name)) == expectedExistingDigest) { "Mod changed after review" }
        val old = treeHash(target)
        val work = File(modsDir, ".m9-batch-$id")
        check(work.mkdir())
        try {
            snapshot(BatchSnapshotSource(name, target, old))
            check(rootIdentity() == identity && treeHash(target) == old &&
                destinationFingerprint(listOf(name)) == expectedExistingDigest) { "Mod changed during snapshot" }
            return BatchPhysicalPlan(id, identity, listOf(BatchStep(name, true, old, "REMOVE")))
        } catch (failure: Exception) {
            work.delete() // only the empty workspace created here
            throw failure
        }
    }

    override fun commit(plan: BatchPhysicalPlan, afterStep: (Int) -> Unit) {
        val workspace = workspace(plan)
        check(plan.steps.indices.all { state(plan, it) in setOf(State.UNTOUCHED, State.ABSENT, State.REMOVAL_READY) }) {
            "Batch content changed before commit"
        }
        for (i in plan.steps.indices) {
            check(state(plan, i) in setOf(State.UNTOUCHED, State.ABSENT, State.REMOVAL_READY)) { "Batch destination changed" }
            val target = safeName(plan.steps[i].name)
            val hold = originalFolder(workspace, i)
            if (plan.steps[i].hadOriginal) {
                check(hold.parentFile.mkdirs() || hold.parentFile.isDirectory)
                check(target.renameTo(hold)) { "Could not preserve original mod" }
            }
            if (!plan.steps[i].removal) check(stageFolder(workspace, i).renameTo(target)) { "Could not activate staged mod" }
            afterStep(i)
        }
        check(plan.steps.indices.all { state(plan, it) in setOf(State.PUBLISHED, State.ADDED, State.REMOVED) }) {
            "Batch postimage could not be verified"
        }
    }

    override fun cleanup(plan: BatchPhysicalPlan) {
        val work = workspace(plan)
        // Only clean a known terminal state, and never follow a linked workspace.
        val states = plan.steps.indices.map { state(plan, it) }
        check(states.all { it in setOf(State.PUBLISHED, State.ADDED, State.REMOVED) } ||
            states.all { it in setOf(State.UNTOUCHED, State.ABSENT, State.REMOVAL_READY) })
        cleanTree(work)
        check(requireNotNull(work.listFiles()).all { it.name in setOf("incoming", "original") })
        for (dir in requireNotNull(work.listFiles())) {
            check(requireNotNull(dir.listFiles()).all { it.name in plan.steps.indices.map { it.toString() } })
        }
        check(work.deleteRecursively())
    }
}

private fun validBatchId(id: String): Boolean = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
private fun validBatchHash(value: String) = Regex("[0-9a-f]{64}").matches(value)

/** Journaled all-or-rollback ZIP installation. The journal is app-private, and
 * the provider/root binding is checked before all physical operations. */
internal class ModBatchTransaction(private val privateRoot: File, private val modsDir: File,
                                   private val backend: BatchPhysicalBackend = DirectBatchPhysicalBackend(modsDir)) {
    companion object { private val processLock = Any() }
    private val journal get() = File(privateRoot, "m9-mod-batch.properties")

    internal fun validateMergeShape(existing: File, source: File) =
        DirectBatchPhysicalBackend(modsDir).validateMergeShape(existing, source)
    internal fun destinationFingerprint(names: List<String>): String = backend.destinationFingerprint(names)
    private fun binding(root: BatchRoot): String = MessageDigest.getInstance("SHA-256")
        .digest(listOf(backend.id, root.canonicalPath, root.key).joinToString("\u0000").toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    internal fun storageBinding(): String = binding(backend.reviewIdentity())

    private fun parse(): BatchPhysicalPlan? {
        if (!journal.isFile || Files.isSymbolicLink(journal.toPath()) || journal.length() !in 1..262144) return null
        val props = Properties().apply { journal.inputStream().use { load(it) } }
        val schema = props.getProperty("schema")
        if (schema !in setOf("1", "2")) return null
        // Historical journals are DIRECT only; never recover with a new provider.
        if (schema == "1" && backend.id != "DIRECT") return null
        if (schema == "2" && props.getProperty("provider") != backend.id) return null
        val root = backend.rootIdentity()
        if (props.getProperty("mods_root") != root.canonicalPath ||
            (schema == "2" && props.getProperty("root_key") != root.key)) return null
        val id = props.getProperty("id") ?: return null
        if (!validBatchId(id)) return null
        val count = props.getProperty("count")?.toIntOrNull() ?: return null
        if (count !in 1..256) return null
        val fields = (0 until count).flatMap { listOf("target.$it", "had.$it", "old.$it", "new.$it") }
        val header = setOf("schema", "mods_root", "id", "count") +
            (if (schema == "2") setOf("provider", "root_key") else emptySet())
        if (props.stringPropertyNames() != header + fields) return null
        val steps = (0 until count).map { i ->
            val name = props.getProperty("target.$i") ?: return null
            val had = when (props.getProperty("had.$i")) { "true" -> true; "false" -> false; else -> return null }
            val old = props.getProperty("old.$i") ?: return null
            val new = props.getProperty("new.$i") ?: return null
            if (!ModTreePaths.valid(name) || (!validBatchHash(new) && !(schema == "2" && had && new == "REMOVE")) ||
                (had && !validBatchHash(old)) || (!had && old.isNotEmpty())) return null
            BatchStep(name, had, old, new)
        }
        if (!ModTreePaths.disjoint(steps.map { it.name })) return null
        return BatchPhysicalPlan(id, root, steps)
    }

    fun pendingProvider(): String? {
        if (!hasPendingRecovery()) return null
        require(journal.isFile && !Files.isSymbolicLink(journal.toPath()) && journal.length() in 1..262144)
        val props = Properties().apply { journal.inputStream().use { load(it) } }
        return when (props.getProperty("schema")) {
            "1" -> "DIRECT"
            "2" -> requireNotNull(props.getProperty("provider")).also { require(it in setOf("DIRECT", "ROOT", "SHIZUKU")) }
            else -> error("Unknown archive recovery journal")
        }
    }

    fun hasPendingRecovery(): Boolean =
        !Files.notExists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)

    fun recover(): Boolean {
        synchronized(processLock) {
            if (!hasPendingRecovery()) return true
            val plan = runCatching { parse() }.getOrNull() ?: return false
            if (!runCatching { backend.rollback(plan) }.getOrDefault(false)) return false
            if (!journal.delete() && hasPendingRecovery()) return false
            runCatching { backend.cleanup(plan) }
            return true
        }
    }

    fun install(entries: List<BatchModEntry>, snapshot: (BatchSnapshotSource) -> Unit,
                              expectedExistingDigest: String? = null,
                              afterStep: (Int) -> Unit = {},
                              expectedStorageBinding: String? = null): Int {
        return execute(entries.map { it.targetName }, false, expectedStorageBinding, afterStep) {
            backend.prepare(it, entries, snapshot, expectedExistingDigest).also { plan ->
                check(plan.steps.size == entries.size)
                entries.zip(plan.steps).forEach { (entry, step) ->
                    entry.exactSourceHash?.let { hash -> check(step.newHash == hash) { "Prepared restore differs from review" } }
                }
            }
        }
    }

    fun remove(name: String, snapshot: (BatchSnapshotSource) -> Unit, expectedExistingDigest: String,
               expectedStorageBinding: String, afterStep: (Int) -> Unit = {}): Int =
        execute(listOf(name), true, expectedStorageBinding, afterStep) {
            backend.prepareRemoval(it, name, snapshot, expectedExistingDigest)
        }

    private fun execute(names: List<String>, removal: Boolean, expectedStorageBinding: String?,
                        afterStep: (Int) -> Unit, prepare: (String) -> BatchPhysicalPlan): Int {
        synchronized(processLock) {
            check(recover()) { "Unresolved multi-mod transaction; manual recovery required" }
            require(backend.id in setOf("DIRECT", "ROOT", "SHIZUKU")) { "Unsupported archive provider" }
            require(names.size in 1..256 && names.all { ModTreePaths.valid(it) } &&
                ModTreePaths.disjoint(names)) { "Invalid mod batch destinations" }
            val observed = backend.reviewIdentity()
            if (expectedStorageBinding != null) check(binding(observed) == expectedStorageBinding) {
                "Archive storage provider or root changed since review"
            }
            val uuid = UUID.randomUUID().toString()
            val plan = prepare(uuid)
            check(plan.id == uuid && plan.root == backend.rootIdentity() && plan.root.key.isNotBlank() &&
                (plan.root == observed || (backend.id == "DIRECT" && observed.key == "ABSENT" &&
                    plan.root.canonicalPath == observed.canonicalPath)) &&
                plan.steps.map { it.name } == names && plan.steps.all {
                    (if (removal) it.removal && it.hadOriginal else validBatchHash(it.newHash)) && (if (it.hadOriginal) validBatchHash(it.oldHash) else it.oldHash.isEmpty())
                }) { "Invalid prepared batch witness" }
            var journalPublished = false
            try {
                check(privateRoot.isDirectory || privateRoot.mkdirs()) { "Private journal storage unavailable" }
                val props = Properties().apply {
                    setProperty("schema", "2")
                    setProperty("provider", backend.id)
                    setProperty("mods_root", plan.root.canonicalPath)
                    setProperty("root_key", plan.root.key)
                    setProperty("id", uuid)
                    setProperty("count", plan.steps.size.toString())
                    plan.steps.forEachIndexed { i, step ->
                        setProperty("target.$i", step.name)
                        setProperty("had.$i", step.hadOriginal.toString())
                        setProperty("old.$i", step.oldHash)
                        setProperty("new.$i", step.newHash)
                    }
                }
                val temp = File(privateRoot, ".m9-batch-$uuid.tmp")
                try {
                    FileOutputStream(temp).use { stream ->
                        props.store(stream, "M9 provider-bound batch rollback journal")
                        stream.fd.sync()
                    }
                    check(!hasPendingRecovery()) { "Mod batch recovery pending" }
                    try {
                        Files.move(temp.toPath(), journal.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                        Files.move(temp.toPath(), journal.toPath())
                    }
                    journalPublished = true
                } finally { temp.delete() }
                check(backend.rootIdentity() == plan.root) { "Mods root changed after journal preparation" }
                backend.commit(plan, afterStep)
                check(journal.delete()) { "Could not complete mod batch journal" }
                journalPublished = false
                runCatching { backend.cleanup(plan) }
                return plan.steps.size
            } catch (failure: Exception) {
                if (journalPublished) {
                    check(recover()) { "Mod batch recovery ambiguous; stop and inspect folders" }
                } else {
                    runCatching { backend.cleanup(plan) }
                }
                throw IllegalStateException("Mod batch rejected; no partial installation committed", failure)
            }
        }
    }
}
