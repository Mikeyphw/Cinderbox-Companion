package com.sdvsync.mods

import java.io.File
import com.sdvsync.local.PlatformStoragePaths
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Properties
import java.util.UUID

enum class ModReplacementMode { MERGE_FILES, CLEAN_REPLACE }

/** A review is bound to the *bytes* of the archive, not merely its filename. */
data class ModReviewChange(
    val modName: String,
    val uniqueId: String,
    val folder: String,
    val action: String,
    val added: Int,
    val replaced: Int,
    val removed: Int
)

data class ModArchivePreview(val sha256: String, val changes: List<ModReviewChange>,
                             val existingDigest: String = "", val replacementMode: ModReplacementMode = ModReplacementMode.CLEAN_REPLACE,
                             val category: String = "",
                             val replacementOverrides: Map<String, ModReplacementMode> = emptyMap(),
                             val manifests: List<com.sdvsync.mods.models.ModManifest> = emptyList(),
                             val inventoryWarning: String? = null,
                             val storageBinding: String = "",
                             val storageProvider: String = "DIRECT",
                             val dependencyBlock: String? = null) {
    val requiresReplacement: Boolean get() = changes.any { it.action != "ADD" }
    fun replacementChoicesComplete(selected: ModReplacementMode?): Boolean =
        !requiresReplacement || selected == replacementMode || changes.filter { it.action != "ADD" }.all {
            replacementOverrides.containsKey(it.uniqueId.lowercase(java.util.Locale.ROOT))
        }
    val approvalKey: String get() = sha256 + ":" + existingDigest + ":" + replacementMode.name + ":" + category + ":" + changes.joinToString("|") {
        "${it.uniqueId}:${it.folder}:${it.action}:${it.added}:${it.replaced}:${it.removed}"
    } + (inventoryWarning?.let { ":inventory-warning:" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray(Charsets.UTF_8)) } ?: "") +
        (if (replacementOverrides.isEmpty()) "" else replacementOverrides.toSortedMap().entries.joinToString("|", prefix = ":overrides:") {
            java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it.key.toByteArray(Charsets.UTF_8)) + "=" + it.value.name
        }) + (if (storageBinding.isEmpty()) "" else ":storage:$storageBinding")
}

data class ModSnapshot(val id: String, val folder: String, val createdAt: Long)

/** File-system safety operations use app-private durable metadata and immutable snapshots. */
internal class ModSafety(private val privateRoot: File, private val modsDir: File) {
    private val backupRoot get() = File(privateRoot, "mod-snapshots")
    private val journal get() = File(privateRoot, "mod-operation.properties")

    private fun validateName(name: String) {
        require(ModTreePaths.valid(name)) { "Invalid mod folder path" }
    }

    private fun ensureNoLinks(root: File) {
        require(PlatformStoragePaths.inspect(root).safe) { "Mod path includes an unsafe symlink" }
        if (root.exists()) {
            root.walkTopDown().forEach { file ->
                require(!Files.isSymbolicLink(file.toPath())) { "Snapshot contains a symlink" }
            }
        }
    }

    fun digest(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                hash.update(buffer, 0, size)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    fun snapshot(folder: File): ModSnapshot? {
        val relative = ModTreePaths.relative(modsDir, folder)
        ModTreePaths.resolve(modsDir, relative)
        if (!folder.exists()) return null
        return retainSnapshot(relative, folder, null)
    }

    /** The provider exports readable bytes; the journal keeps the original relative identity. */
    fun snapshot(source: BatchSnapshotSource): ModSnapshot {
        validateName(source.name)
        ensureNoLinks(source.files)
        val hasher = DirectBatchPhysicalBackend(modsDir)
        check(hasher.treeHash(source.files) == source.expectedHash) { "Snapshot source changed" }
        return retainSnapshot(source.name, source.files, source.expectedHash)
    }

    private fun retainSnapshot(relative: String, folder: File, expectedHash: String?): ModSnapshot {
        check(folder.isDirectory) { "Mod replacement target is not a directory" }
        ensureNoLinks(folder)
        check(backupRoot.mkdirs() || backupRoot.isDirectory) { "Cannot create retained mod backup directory" }
        val id = UUID.randomUUID().toString()
        val staging = File(backupRoot, ".$id.tmp")
        val destination = File(backupRoot, id)
        check(staging.mkdir()) { "Cannot stage mod snapshot" }
        try {
            val data = File(staging, "files")
            check(folder.copyRecursively(data, overwrite = false)) { "Mod snapshot copy failed" }
            if (expectedHash != null) check(DirectBatchPhysicalBackend(modsDir).treeHash(data) == expectedHash) {
                "Retained mod snapshot differs from the approved original"
            }
            val metadata = Properties().apply {
                setProperty("folder", relative)
                setProperty("created_at", System.currentTimeMillis().toString())
                if (expectedHash != null) setProperty("sha256", expectedHash)
            }
            File(staging, "snapshot.properties").outputStream().use { metadata.store(it, "Mod snapshot") }
            check(staging.renameTo(destination)) { "Cannot commit retained mod snapshot" }
            return ModSnapshot(id, relative, metadata.getProperty("created_at").toLong())
        } finally {
            if (staging.exists()) staging.deleteRecursively()
        }
    }

    fun list(): List<ModSnapshot> = backupRoot.listFiles()?.filter { it.isDirectory &&
        Regex("[0-9a-f-]{36}").matches(it.name) && File(it, "files").isDirectory &&
        File(it, "snapshot.properties").isFile
    }?.mapNotNull { item ->
        runCatching {
            val data = Properties().apply {
                File(item, "snapshot.properties").inputStream().use { load(it) }
            }
            val folder = data.getProperty("folder") ?: return@runCatching null
            validateName(folder)
            ModSnapshot(item.name, folder, data.getProperty("created_at").toLong())
        }.getOrNull()
    }?.sortedByDescending { it.createdAt } ?: emptyList()

    fun begin(folder: String, snapshot: ModSnapshot?, operation: String) {
        check(!journal.exists()) { "Unresolved mod transaction; reopen Mods to recover it" }
        validateName(folder)
        check(privateRoot.isDirectory || privateRoot.mkdirs()) { "Mod journal storage unavailable" }
        val props = Properties().apply {
            setProperty("folder", folder)
            setProperty("snapshot", snapshot?.id ?: "")
            setProperty("operation", operation)
        }
        val temp = File(privateRoot, "mod-operation.tmp")
        temp.outputStream().use { props.store(it, "Interrupted mod operation recovery") }
        check(temp.renameTo(journal)) { "Cannot commit mod operation journal" }
    }

    fun complete() {
        check(journal.delete() || !journal.exists()) { "Cannot clear mod operation journal" }
    }

    /** Only automatic recovery of a *missing* target; ambiguity is never deleted. */
    fun hasPendingRecovery(): Boolean =
        !java.nio.file.Files.notExists(journal.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)

    fun recover(): Boolean {
        if (!journal.exists()) return true
        val data = Properties().apply { journal.inputStream().use { load(it) } }
        val name = data.getProperty("folder") ?: return false
        runCatching { validateName(name) }.getOrElse { return false }
        val target = runCatching { ModTreePaths.resolve(modsDir, name) }.getOrElse { return false }
        // An initial install has no prior snapshot. Its journal is ambiguous after a crash:
        // neither a missing target nor an unrecognized existing directory proves success.
        // Keep the journal and block further modifications until explicitly reviewed.
        val id = data.getProperty("snapshot")?.takeIf { Regex("[0-9a-f-]{36}").matches(it) }
            ?: return false
        // The journal must name an actual retained snapshot for this same folder.
        // A syntactically valid ID (or another mod's snapshot) proves nothing.
        if (list().none { it.id == id && it.folder == name }) return false
        val previous = File(backupRoot, "$id/files")
        if (!previous.isDirectory) return false
        if (runCatching { ensureNoLinks(previous) }.isFailure) return false
        if (target.exists()) {
            // An existing mod is safe to leave alone, not automatically overwrite.
            if (runCatching { ensureNoLinks(target) }.isFailure) return false
            return target.isDirectory && File(target, "manifest.json").isFile &&
                runCatching { complete() }.isSuccess
        }
        val stage = File(modsDir, ".m5-recover-${UUID.randomUUID()}")
        if (!previous.copyRecursively(stage, overwrite = false)) return false
        if (!stage.renameTo(target)) return false
        complete()
        return true
    }

    fun snapshotSource(id: String): BatchSnapshotSource {
        val snapshot = list().single { it.id == id }
        val source = File(backupRoot, "${snapshot.id}/files")
        ensureNoLinks(source)
        check(source.isDirectory && File(source, "manifest.json").isFile)
        val hash = DirectBatchPhysicalBackend(modsDir).treeHash(source)
        val metadata = File(source.parentFile, "snapshot.properties")
        check(Files.isRegularFile(metadata.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) && metadata.length() in 1..16384L)
        val props = Properties().apply {
            Files.newInputStream(metadata.toPath(), java.nio.file.StandardOpenOption.READ, java.nio.file.LinkOption.NOFOLLOW_LINKS).use { load(it) }
        }
        check(props.getProperty("folder") == snapshot.folder)
        props.getProperty("sha256")?.let { check(it == hash) { "Retained snapshot checksum changed" } }
        return BatchSnapshotSource(snapshot.folder, source, hash)
    }

    fun snapshotManifest(id: String): File? {
        val snapshot = list().firstOrNull { it.id == id } ?: return null
        val source = File(backupRoot, "${snapshot.id}/files")
        ensureNoLinks(source)
        return File(source, "manifest.json").takeIf { it.isFile }
    }

    fun restore(id: String): Boolean {
        require(Regex("[0-9a-f-]{36}").matches(id)) { "Invalid snapshot identifier" }
        check(recover()) { "Unresolved previous mod operation" }
        val backup = list().firstOrNull { it.id == id } ?: return false
        val source = File(backupRoot, "$id/files")
        ensureNoLinks(source)
        val target = ModTreePaths.resolve(modsDir, backup.folder)
        ensureNoLinks(target)
        val current = snapshot(target) // Restore must itself be reversible.
        val stage = File(modsDir, ".m5-restore-${UUID.randomUUID()}")
        check(source.copyRecursively(stage, overwrite = false)) { "Could not prepare restore" }
        val hold = File(modsDir, ".m5-hold-${UUID.randomUUID()}")
        begin(backup.folder, current, "restore")
        try {
            if (target.exists()) check(target.renameTo(hold)) { "Cannot move existing mod aside" }
            check(stage.renameTo(target)) { "Cannot activate restored mod" }
            complete()
            if (hold.exists()) hold.deleteRecursively()
            return true
        } catch (failure: Exception) {
            if (!target.exists() && hold.exists()) hold.renameTo(target)
            throw failure
        } finally {
            if (stage.exists()) stage.deleteRecursively()
        }
    }
}

/** A durable FIFO of downloaded mod archives, retaining the legacy head filename. */
internal class ModReviewQueue(private val root: File) {
    companion object {
        private val queueLock = Any()
        private val changes = kotlinx.coroutines.flow.MutableStateFlow(0L)
        val revision: kotlinx.coroutines.flow.StateFlow<Long> = changes
        private fun changed() { changes.value++ }
    }
    private val pending get() = File(root, "mod-review-pending.zip")
    private val metadata get() = File(root, "mod-review-pending.properties")
    private val backlog get() = File(root, "mod-review-backlog")

    data class Receipt(val name: String, val source: String, val modId: String,
        val fileId: String, val sha256: String, val jobId: String, val batchManaged: Boolean? = null,
        val autoScope: String? = null, val queueId: String? = null, val explicitInstall: Boolean = false,
        val importKey: String? = null)

    private fun next(): File? = backlog.listFiles()?.filter {
        it.isFile && it.name.startsWith("item-") && it.name.endsWith(".zip") && File(backlog, it.name.removeSuffix(".zip") + ".properties").isFile
    }?.minByOrNull { it.name }

    private val promotion get() = File(root, ".mod-review-promotion")
    private val rotation get() = File(root, ".mod-review-rotation")
    private val clearing get() = File(root, ".mod-review-clearing")
    private val admissionMarkers get() = File(root, "mod-review-import-receipts")

    /** Complete only a witnessed two-file publish. A malformed witness is never
     * interpreted as an archive or silently discarded. */
    private fun recoverStaged(directory: File) {
        // Unpublished temporary metadata is never an admission witness.
        directory.listFiles().orEmpty().filter { it.isFile &&
            (it.name == ".mod-review-pending.receipt.tmp" ||
                it.name.startsWith(".item-") && it.name.endsWith(".receipt.tmp")) }.forEach { it.delete() }
        val staged = directory.listFiles().orEmpty().filter {
            it.isFile && it.name.startsWith(".") && it.name.endsWith(".staging.properties") &&
                (it.name.startsWith(".item-") || it.name == ".mod-review-pending.staging.properties")
        }
        require(staged.size <= 24) { "Too many interrupted review admissions" }
        directory.listFiles().orEmpty().filter { it.isFile && it.name.startsWith(".") &&
            it.name.endsWith(".staging.zip") && (it.name.startsWith(".item-") ||
                it.name == ".mod-review-pending.staging.zip") }.forEach { orphan ->
            if (!File(directory, orphan.name.removeSuffix(".zip") + ".properties").exists()) orphan.delete()
        }
        staged.forEach { props ->
            val base = props.name.removePrefix(".").removeSuffix(".staging.properties")
            val archive = File(directory, "$base.zip")
            val stage = File(directory, ".$base.staging.zip")
            val data = File(directory, "$base.properties")
            val receipt = readReceipt(props)
            check(Regex("[a-f0-9]{64}").matches(receipt.sha256) && receipt.queueId != null &&
                !data.exists() && archive.exists() != stage.exists()) { "Interrupted review admission requires inspection" }
            val bytes = if (archive.exists()) archive else stage
            // Recovery restores only private staging, not approval. The exact
            // receipt SHA is checked by archiveForReview's planner or archive().
            // Never hash a multi-GiB file on the UI-thread queue listing path.
            check(bytes.isFile && bytes.length() in 1..1_073_741_824L)
            if (bytes == stage) check(stage.renameTo(archive))
            check(props.renameTo(data))
            markImportAdmission(receipt.importKey)
            changed()
        }
    }

    private fun finishPromotion() {
        if (!promotion.isFile) return
        val base = promotion.readText().trim()
        require(base.matches(Regex("item-[0-9]+-[a-f0-9-]{36}"))) { "Invalid review promotion witness" }
        val archive = File(backlog, "$base.zip")
        val props = File(backlog, "$base.properties")
        check(archive.exists() != pending.exists() && props.exists() != metadata.exists()) {
            "Interrupted review promotion is ambiguous"
        }
        if (!pending.exists()) check(archive.renameTo(pending)) { "Cannot restore pending review archive" }
        if (!metadata.exists()) check(props.renameTo(metadata)) { "Cannot restore pending review metadata" }
        check(promotion.delete()) { "Cannot clear review promotion witness" }
    }

    private fun finishRotation() {
        if (!rotation.isFile) return
        val base = rotation.readText().trim()
        require(base.matches(Regex("item-[0-9]+-[a-f0-9-]{36}")))
        val archive = File(backlog, "$base.zip")
        val props = File(backlog, "$base.properties")
        check(archive.exists() != pending.exists() && props.exists() != metadata.exists()) {
            "Interrupted review rotation is ambiguous"
        }
        if (!archive.exists()) check(pending.renameTo(archive))
        if (!props.exists()) check(metadata.renameTo(props))
        check(rotation.delete())
    }

    /** Move the exact unapproved head behind other reviews, without touching ZIP
     * bytes or download identity. Useful when an earlier required provider arrives late. */
    fun deferHead(expected: Receipt) = synchronized(queueLock) {
        promoteIfNeeded()
        check(receipt() == expected && expected.autoScope == null && pendingCount() > 1 &&
            pending.isFile && metadata.isFile) { "Review head changed or cannot be deferred" }
        val latest = backlog.listFiles().orEmpty().mapNotNull {
            it.name.takeIf { name -> name.startsWith("item-") }
                ?.removePrefix("item-")?.substringBefore('-')?.toLongOrNull()
        }.maxOrNull() ?: 0
        val base = "item-${maxOf(System.currentTimeMillis(), latest + 1)}-${UUID.randomUUID()}"
        val temp = File(root, ".mod-review-rotation.tmp")
        try {
            temp.outputStream().use { out -> out.write(base.toByteArray()); out.fd.sync() }
            Files.move(temp.toPath(), rotation.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            finishRotation()
            promoteIfNeeded()
            changed()
        } finally { temp.delete() }
    }

    private fun finishClear() {
        if (!clearing.isFile) return
        val id = clearing.readText()
        require(UUID.fromString(id).toString() == id)
        if (metadata.isFile) {
            val receipt = readReceipt(metadata)
            check(receipt.queueId == id) { "Interrupted review removal does not match head" }
            markImportAdmission(receipt.importKey)
        } else check(!pending.exists()) { "Interrupted review removal has no receipt" }
        check(pending.delete() || !pending.exists())
        check(metadata.delete() || !metadata.exists())
        check(clearing.delete())
    }

    private fun promoteIfNeeded() {
        finishClear()
        finishPromotion()
        finishRotation()
        recoverStaged(root)
        recoverStaged(backlog)
        if (pending.exists() || metadata.exists()) return
        val archive = next() ?: return
        val base = archive.name.removeSuffix(".zip")
        val temporary = File(root, ".mod-review-promotion.tmp")
        try {
            temporary.outputStream().use { out -> out.write(base.toByteArray()); out.fd.sync() }
            Files.move(temporary.toPath(), promotion.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            finishPromotion()
        } finally { temporary.delete() }
    }

    fun hasPending(): Boolean = synchronized(queueLock) {
        promoteIfNeeded()
        pending.exists() || metadata.exists() || next() != null
    }

    fun pendingCount(): Int = synchronized(queueLock) {
        promoteIfNeeded()
        (if (pending.exists() || metadata.exists()) 1 else 0) +
            (backlog.listFiles()?.count { it.isFile && it.name.startsWith("item-") && it.name.endsWith(".zip") &&
                File(backlog, it.name.removeSuffix(".zip") + ".properties").isFile } ?: 0)
    }

    /**
     * The archive planner hashes the exact bytes it extracts. Avoid a second
     * full checksum read in the review/commit path; callers must compare the
     * computed digest to this exact receipt before allowing approval.
     */
    fun archiveForReview(expected: Receipt): File? = synchronized(queueLock) {
        promoteIfNeeded()
        if (!metadata.isFile || receipt() != expected) return@synchronized null
        if (expected.sha256.isNotBlank() && !Regex("[a-f0-9]{64}").matches(expected.sha256))
            return@synchronized null
        pending.takeIf { it.isFile }
    }

    fun archive(): File? = synchronized(queueLock) {
        promoteIfNeeded()
        val file = pending.takeIf { it.isFile && metadata.isFile } ?: return@synchronized null
        val expected = receipt().sha256
        if (expected.isBlank()) return@synchronized file // pre-CB-NX02 legacy archive
        if (!Regex("[a-f0-9]{64}").matches(expected)) return@synchronized null
        val actual = runCatching {
            val sha = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    sha.update(buffer, 0, size)
                }
            }
            sha.digest().joinToString("") { "%02x".format(it) }
        }.getOrNull()
        file.takeIf { actual == expected }
    }

    private fun readReceipt(data: File): Receipt {
        val props = Properties()
        if (data.isFile) data.inputStream().use { props.load(it) }
        return Receipt(props.getProperty("name") ?: "Mod archive",
            props.getProperty("source") ?: "local",
            props.getProperty("mod_id") ?: "",
            props.getProperty("file_id") ?: "",
            props.getProperty("sha256") ?: "",
            props.getProperty("job_id") ?: "",
            props.getProperty("batch_managed")?.let { value ->
                when (value) { "true" -> true; "false" -> false; else -> error("Invalid review origin") }
            }, props.getProperty("auto_scope")?.also { require(Regex("[a-f0-9]{64}").matches(it)) },
            props.getProperty("queue_id")?.also { require(UUID.fromString(it).toString() == it) },
            props.getProperty("explicit_install") == "true", props.getProperty("import_key"))
    }

    fun receipt(): Receipt = synchronized(queueLock) {
        promoteIfNeeded()
        readReceipt(metadata)
    }

    private fun automaticEntries(): List<Pair<File, File>> {
        promoteIfNeeded()
        return listOf(pending to metadata).filter { (zip, props) -> zip.isFile && props.isFile } +
            backlog.listFiles().orEmpty().filter { it.isFile && it.name.startsWith("item-") && it.name.endsWith(".zip") }.sortedBy { it.name }
                .map { it to File(backlog, it.name.removeSuffix(".zip") + ".properties") }
                .filter { it.second.isFile }
    }

    /** An admission marker records queueing, never installation. It survives
     * consumption while an import checkpoint is pending. */
    private fun markImportAdmission(key: String?, duplicate: Boolean = false) {
        if (key == null) return
        require(key.matches(Regex("[a-f0-9-]{36}-[0-9]+-[0-9]+")))
        check(admissionMarkers.isDirectory || admissionMarkers.mkdirs())
        val marker = File(admissionMarkers, key)
        if (!marker.exists()) {
            val stage = File(admissionMarkers, ".$key")
            stage.outputStream().use { out -> out.write((if (duplicate) "duplicate:$key" else key).toByteArray()); out.fd.sync() }
            Files.move(stage.toPath(), marker.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }
    }

    fun importAdmitted(key: String): Boolean = synchronized(queueLock) {
        require(key.matches(Regex("[a-f0-9-]{36}-[0-9]+-[0-9]+")))
        val matches = automaticEntries().map { (_, data) -> readReceipt(data) }
            .filter { it.source == "local" && it.importKey == key }
        check(matches.size <= 1) { "Ambiguous import receipt" }
        if (matches.isNotEmpty()) markImportAdmission(key)
        File(admissionMarkers, key).isFile
    }

    fun importWasDuplicate(key: String): Boolean = synchronized(queueLock) {
        require(key.matches(Regex("[a-f0-9-]{36}-[0-9]+-[0-9]+")))
        val marker = File(admissionMarkers, key)
        marker.isFile && marker.readText() == "duplicate:$key"
    }

    fun forgetImportAdmissions(id: String) = synchronized(queueLock) {
        require(UUID.fromString(id).toString() == id)
        admissionMarkers.listFiles().orEmpty().filter { it.name.startsWith("$id-") || it.name.startsWith(".$id-") }
            .forEach { it.delete() }
    }

    fun automaticReceipts(): List<Receipt> = synchronized(queueLock) {
        automaticEntries().mapNotNull { (_, data) ->
            runCatching { readReceipt(data) }.getOrNull()?.takeIf { it.importKey == null && it.autoScope != null && it.queueId != null && it.batchManaged != true }
        }
    }

    private fun exactEntry(expected: Receipt): Pair<File, File> =
        automaticEntries().filter { (_, data) -> runCatching { readReceipt(data) == expected }.getOrDefault(false) }
            .singleOrNull() ?: error("Exact queued archive missing or ambiguous")

    fun <T> withAutomaticReceipt(expected: Receipt, action: (File) -> T): T = synchronized(queueLock) {
        check(expected.autoScope != null && expected.queueId != null && expected.batchManaged != true) { "Archive was not authorized for automatic installation" }
        action(exactEntry(expected).first)
    }

    fun clearAutomatic(expected: Receipt) = synchronized(queueLock) {
        // Automatic permission has already been consumed before commit.
        val (zip, props) = exactEntry(expected.copy(autoScope = null, explicitInstall = false))
        markImportAdmission(expected.importKey)
        check(zip.delete() && props.delete()) { "Cannot remove committed archive receipt" }
        promoteIfNeeded()
        changed()
    }

    /** Identity is retained even when ZIP bytes or previewing fail. Missing metadata is not authority. */
    fun headReceipt(): Receipt? = synchronized(queueLock) {
        promoteIfNeeded()
        if (!metadata.isFile) null else receipt()
    }

    fun <T> withReceipt(expected: Receipt, action: () -> T): T = synchronized(queueLock) {
        check(receipt() == expected && hasPending()) { "Review head changed; reopen the archive" }
        action()
    }

    fun description(): String = receipt().name
    fun source(): Pair<String, String> = receipt().let { it.source to it.modId }

    fun enqueue(file: File, name: String, source: String, modId: String,
                fileId: String = "", jobId: String = "", batchManaged: Boolean? = null,
                autoScope: String? = null, importKey: String? = null, beforeAdmission: () -> Unit = {}) = synchronized(queueLock) {
        require(importKey == null || source == "local" && jobId.isEmpty() && autoScope == null &&
            importKey.matches(Regex("[a-f0-9-]{36}-[0-9]+-[0-9]+")))
        require(autoScope == null || (batchManaged != true && Regex("[a-f0-9]{64}").matches(autoScope)))
        require(file.isFile && file.length() in 1..1_073_741_824L) { "Invalid mod archive size" }
        require(fileId.isEmpty() || Regex("[1-9][0-9]{0,11}").matches(fileId)) {
            "Invalid Nexus file identifier"
        }
        check(root.isDirectory || root.mkdirs()) { "Cannot access pending review storage" }
        promoteIfNeeded()
        check(pendingCount() < 24) { "Review queue is full; finish or discard an archive first" }
        val existingLocalReceipts = if (importKey != null) automaticEntries().map { (_, data) -> readReceipt(data) }
            .filter { it.source == "local" } else emptyList()
        val useHead = !pending.exists() && !metadata.exists()
        val directory = if (useHead) root else backlog
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create review backlog" }
        val base = if (useHead) "mod-review-pending"
                   else {
                       val latest = directory.listFiles().orEmpty().mapNotNull {
                           it.name.takeIf { name -> name.startsWith("item-") }
                               ?.removePrefix("item-")?.substringBefore('-')?.toLongOrNull()
                       }.maxOrNull() ?: 0L
                       val timestamp = maxOf(System.currentTimeMillis(), latest + 1)
                       "item-$timestamp-${UUID.randomUUID()}"
                   }
        val archive = File(directory, "$base.zip")
        val data = File(directory, "$base.properties")
        val stage = File(directory, ".$base.staging.zip")
        val stageProps = File(directory, ".$base.staging.properties")
        check(!archive.exists() && !data.exists()) { "Review destination occupied" }
        val digest = MessageDigest.getInstance("SHA-256")
        val queueId = UUID.randomUUID().toString()
        beforeAdmission()
        try {
            file.inputStream().buffered().use { input ->
                stage.outputStream().buffered().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        digest.update(buf, 0, n)
                        output.write(buf, 0, n)
                    }
                }
            }
            check(stage.length() == file.length()) { "Archive staging incomplete" }
            java.io.RandomAccessFile(stage, "rw").use { it.fd.sync() }
            val digestHex = digest.digest().joinToString("") { "%02x".format(it) }
            if (importKey != null) {
                val duplicate = existingLocalReceipts.firstOrNull { it.sha256 == digestHex }
                if (duplicate != null) {
                    markImportAdmission(importKey, duplicate = true)
                    return@synchronized duplicate
                }
            }
            val props = Properties().apply {
                setProperty("name", name.take(150)); setProperty("source", source.take(50))
                setProperty("mod_id", modId.take(100)); setProperty("file_id", fileId)
                setProperty("sha256", digestHex); setProperty("job_id", jobId.take(64))
                batchManaged?.let { setProperty("batch_managed", it.toString()) }
                autoScope?.let { setProperty("auto_scope", it) }
                setProperty("queue_id", queueId)
                importKey?.let { setProperty("import_key", it) }
            }
            val witness = File(directory, ".${base}.receipt.tmp")
            try {
                witness.outputStream().use { props.store(it, "Redacted mod download receipt"); it.fd.sync() }
                Files.move(witness.toPath(), stageProps.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            } finally { witness.delete() }
            check(stage.renameTo(archive)) { "Cannot publish review archive" }
            check(stageProps.renameTo(data)) { "Cannot publish review receipt" }
            markImportAdmission(importKey)
            changed()
            Receipt(name.take(150), source.take(50), modId.take(100), fileId, digestHex, jobId.take(64), batchManaged, autoScope, queueId, importKey = importKey)
        } finally {
            if (!stageProps.exists()) stage.delete()
            // If publish was interrupted after the durable witness, keep both
            // files so the next open can verify and finish the admission.
        }
    }

    private fun writeReceiptProperties(data: File, props: Properties) {
        val staged = File(data.parentFile, ".${data.name}.auto")
        try {
            staged.outputStream().use { props.store(it, "Redacted mod download receipt") }
            Files.move(staged.toPath(), data.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        } finally { staged.delete() }
    }

    data class LocalDecision(val mode: ModReplacementMode?, val category: String)
    fun localDecision(expected: Receipt): LocalDecision? = synchronized(queueLock) {
        if (expected.importKey == null) return@synchronized null
        val (_, data) = exactEntry(expected)
        val props = Properties().apply { data.inputStream().use { load(it) } }
        LocalDecision(props.getProperty("review_mode")?.let { ModReplacementMode.valueOf(it) },
            props.getProperty("review_category").orEmpty())
    }

    fun saveLocalDecision(expected: Receipt, mode: ModReplacementMode?, category: String) = synchronized(queueLock) {
        require(expected.importKey != null && category.length <= 2048)
        val (_, data) = exactEntry(expected)
        val props = Properties().apply { data.inputStream().use { load(it) } }
        if (mode == null) props.remove("review_mode") else props.setProperty("review_mode", mode.name)
        props.setProperty("review_category", category)
        writeReceiptProperties(data, props)
    }

    fun localInstallStarted(expected: Receipt): Boolean = synchronized(queueLock) {
        if (expected.importKey == null) return@synchronized false
        val (_, data) = exactEntry(expected)
        Properties().apply { data.inputStream().use { load(it) } }.getProperty("install_started") == "true"
    }

    /** Never automatically retry a local install whose commit outcome wasn't observed. */
    fun beginLocalInstall(expected: Receipt, approvalKey: String? = null) = synchronized(queueLock) {
        if (expected.importKey == null) return@synchronized
        val (_, data) = exactEntry(expected)
        val props = Properties().apply { data.inputStream().use { load(it) } }
        check(props.getProperty("install_started") != "true") { "Previous installation outcome needs inspection" }
        props.setProperty("install_started", "true")
        if (approvalKey != null) props.setProperty("install_preimage", approvalFingerprint(approvalKey))
        writeReceiptProperties(data, props)
    }

    private fun approvalFingerprint(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    /** Only a freshly recovered, unchanged preimage is evidence that retry is safe. */
    fun recoverLocalInstall(expected: Receipt, approvalKey: String): Boolean = synchronized(queueLock) {
        if (expected.importKey == null) return@synchronized true
        val (_, data) = exactEntry(expected)
        val props = Properties().apply { data.inputStream().use { load(it) } }
        if (props.getProperty("install_started") != "true") return@synchronized true
        if (props.getProperty("install_preimage") != approvalFingerprint(approvalKey)) return@synchronized false
        props.remove("install_started")
        props.remove("install_preimage")
        writeReceiptProperties(data, props)
        true
    }

    /** Explicit Install can authorize a current, non-batch receipt even in download-only mode. */
    fun authorizeInstall(expected: Receipt, scope: String): Receipt = synchronized(queueLock) {
        require(expected.importKey == null && expected.batchManaged != true && Regex("[a-f0-9]{64}").matches(expected.sha256) &&
            Regex("[a-f0-9]{64}").matches(scope))
        val (_, data) = exactEntry(expected)
        val props = Properties()
        data.inputStream().use { props.load(it) }
        val id = expected.queueId ?: UUID.randomUUID().toString()
        props.setProperty("queue_id", id)
        props.setProperty("auto_scope", scope)
        props.setProperty("explicit_install", "true")
        writeReceiptProperties(data, props)
        expected.copy(autoScope = scope, queueId = id, explicitInstall = true)
    }

    /** Consume automatic permission before committing, or when specific review is required. */
    fun disableAuto(expected: Receipt) = synchronized(queueLock) {
        if (expected.autoScope == null) return@synchronized
        val (_, data) = exactEntry(expected)
        val props = Properties()
        data.inputStream().use { props.load(it) }
        props.remove("auto_scope")
        props.remove("explicit_install")
        writeReceiptProperties(data, props)
    }

    fun clear() = synchronized(queueLock) {
        promoteIfNeeded()
        val receipt = readReceipt(metadata)
        markImportAdmission(receipt.importKey)
        if (receipt.queueId != null) {
            val temp = File(root, ".mod-review-clearing.tmp")
            try {
                temp.outputStream().use { out -> out.write(receipt.queueId.toByteArray()); out.fd.sync() }
                Files.move(temp.toPath(), clearing.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                finishClear()
            } finally { temp.delete() }
        } else {
            check(pending.delete() || !pending.exists()) { "Cannot remove reviewed archive" }
            check(metadata.delete() || !metadata.exists()) { "Cannot remove review receipt" }
        }
        promoteIfNeeded()
        changed()
    }
}
