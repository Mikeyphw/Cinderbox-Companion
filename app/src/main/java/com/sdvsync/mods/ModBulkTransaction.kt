package com.sdvsync.mods

import com.sdvsync.local.PlatformStoragePaths
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Locale
import java.util.Properties
import java.util.UUID

internal enum class BulkMoveKind { TOGGLE, RELOCATE, CATEGORY_RENAME, CATEGORY_CREATE, CATEGORY_REMOVE;
    fun reverse(): BulkMoveKind = when (this) {
        CATEGORY_CREATE -> CATEGORY_REMOVE
        CATEGORY_REMOVE -> CATEGORY_CREATE
        else -> this
    }
}

/** A review for one exact, immutable set of reversible folder changes. Never a UI token alone. */
internal data class BulkFolderReview(
    val identity: String,
    val inventoryFingerprint: String,
    val rootWitness: String,
    val moves: List<ProfileFolderMove>,
    val sourceHashes: List<String>,
    val kind: BulkMoveKind = BulkMoveKind.TOGGLE,
    val undoReceiptDigest: String? = null
)

/**
 * M25-03 R2A engine extended by CB-MOD10.
 * One app-private journal covers the whole batch; an uncommitted crash rolls BACK.
 * A successful production operation atomically promotes the journal to the last undo receipt.
 * Byte digests and root direct-child identity are checked before each mutation/recovery.
 */
internal class ModBulkTransaction(private val privateRoot: File, private val modsDir: File) {
    companion object {
        private val processLock = Any()
        private const val MAX_STEPS = 512
        private const val MAX_FILES = 100_000
        private const val MAX_DEPTH = 48
        private const val MAX_BYTES = 1024L * 1024L * 1024L // Fail closed, not partial hashing.
        private const val JOURNAL_NAME = "m25-bulk-transaction.properties"
    }
    private val journal get() = File(privateRoot, JOURNAL_NAME)
    private val undoReceipt get() = File(privateRoot, "cbmod10-last-organization.properties")
    private val usedTokens = mutableSetOf<String>()

    private fun exists(f: File): Boolean = Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)
    private fun sha(): MessageDigest = MessageDigest.getInstance("SHA-256")
    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    private fun MessageDigest.text(text: String) { update(text.toByteArray(Charsets.UTF_8)); update(0) }
    private fun attrs(file: File): BasicFileAttributes = Files.readAttributes(
        file.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    private fun root(): File {
        require(PlatformStoragePaths.inspect(modsDir).safe) { "Unsafe Mods storage" }
        require(modsDir.isAbsolute && modsDir.isDirectory && modsDir.canRead() && modsDir.canWrite()) {
            "Mods storage unavailable"
        }
        require(!Files.isSymbolicLink(modsDir.toPath())) { "Mods root is a symlink" }
        return modsDir.canonicalFile
    }

    private fun child(name: String, canonicalRoot: File): File {
        require(modsDir.canonicalFile == canonicalRoot) { "Mods root changed" }
        return ModTreePaths.resolve(modsDir, name)
    }

    private fun visibleCategory(path: String): Boolean = ModTreePaths.valid(path) &&
        !ModTreePaths.disabled(path) && !path.split('/').any { it.endsWith(".disabled", true) }

    /** Check shapes even during recovery, when exactly one side may exist. Empty is a sentinel,
     * never a resolved path or a reference to Mods root. */
    private fun validateShape(moves: List<ProfileFolderMove>, canonicalRoot: File, kind: BulkMoveKind) {
        require(moves.size in 1..MAX_STEPS) { "Bulk size must be 1..512" }
        if (kind == BulkMoveKind.CATEGORY_CREATE || kind == BulkMoveKind.CATEGORY_REMOVE) {
            val move = moves.single()
            val path = if (kind == BulkMoveKind.CATEGORY_CREATE) {
                require(move.from.isEmpty()); move.to
            } else {
                require(move.to.isEmpty()); move.from
            }
            require(visibleCategory(path)) { "Unsafe category" }
            child(path, canonicalRoot)
            return
        }
        val from = moves.map { it.from.lowercase(Locale.ROOT) }
        val to = moves.map { it.to.lowercase(Locale.ROOT) }
        require(from.distinct().size == moves.size && to.distinct().size == moves.size &&
            from.toSet().intersect(to.toSet()).isEmpty() && ModTreePaths.disjoint(from + to)) {
            "Ambiguous source or destination"
        }
        if (kind == BulkMoveKind.CATEGORY_RENAME) require(moves.size == 1)
        moves.forEach { move ->
            child(move.from, canonicalRoot); child(move.to, canonicalRoot)
            require(move.from != move.to)
            when (kind) {
                BulkMoveKind.TOGGLE -> require(
                    ModTreePaths.toggle(move.from, move.from.substringAfterLast('/').startsWith(".")) == move.to
                ) { "Only exact SMAPI dot toggles are allowed" }
                BulkMoveKind.RELOCATE -> require(
                    move.from.substringAfterLast('/') == move.to.substringAfterLast('/') &&
                    !ModTreePaths.hiddenParent(move.from) && !ModTreePaths.hiddenParent(move.to)
                ) { "Moves must preserve the mod folder name and enabled state" }
                BulkMoveKind.CATEGORY_RENAME -> require(visibleCategory(move.from) && visibleCategory(move.to) &&
                    move.from.substringBeforeLast('/', "") == move.to.substringBeforeLast('/', "")) {
                    "Rename a visible category within its existing parent"
                }
                else -> error("Unexpected move kind")
            }
        }
    }

    private fun emptyHash(): String = hex(sha().apply { text("D:") }.digest())

    private fun validatePresent(file: File, kind: BulkMoveKind) {
        require(file.isDirectory && !Files.isSymbolicLink(file.toPath())) { "Source missing or not a directory" }
        when (kind) {
            BulkMoveKind.RELOCATE -> require(File(file, "manifest.json").isFile &&
                !Files.isSymbolicLink(File(file, "manifest.json").toPath())) { "Not a mod folder" }
            BulkMoveKind.CATEGORY_RENAME -> require(requireNotNull(file.listFiles()).none {
                it.name.equals("manifest.json", true)
            }) { "Category is a mod folder" }
            BulkMoveKind.CATEGORY_CREATE, BulkMoveKind.CATEGORY_REMOVE -> require(
                requireNotNull(file.listFiles()).isEmpty()) { "Only empty categories can be removed" }
            BulkMoveKind.TOGGLE -> Unit // historical isolated fixture contract
        }
    }

    private fun validateMoves(moves: List<ProfileFolderMove>, canonicalRoot: File,
                              kind: BulkMoveKind): List<File> {
        validateShape(moves, canonicalRoot, kind)
        val source = moves.filter { it.from.isNotEmpty() }.map { child(it.from, canonicalRoot) }
        val target = moves.filter { it.to.isNotEmpty() }.map { child(it.to, canonicalRoot) }
        source.forEach { validatePresent(it, kind) }
        target.forEach { require(!exists(it)) { "Destination already exists: ${it.name}" } }
        return source
    }

    /** Read every regular byte in a mod subtree. Never follow symlinks or special files. */
    private fun treeHash(directory: File, aggregate: LongArray? = null): String {
        require(directory.isDirectory && !Files.isSymbolicLink(directory.toPath())) {
            "Missing or linked mod folder" }
        val digest = sha()
        val budget = longArrayOf(0L, 0L)
        fun walk(node: File, relative: String, depth: Int) {
            require(depth <= MAX_DEPTH) { "Mod directory nesting exceeds limit" }
            val a = attrs(node)
            require(!a.isSymbolicLink && !a.isOther) { "Special or linked mod entry" }
            budget[0]++
            require(budget[0] <= MAX_FILES) { "Too many mod files" }
            if (aggregate != null) {
                aggregate[0]++
                require(aggregate[0] <= 250_000) { "Organization review exceeds file count limit" }
            }
            // Reject shared inodes where the platform exposes a POSIX hard-link count.
            val nlink = runCatching {
                Files.getAttribute(node.toPath(), "unix:nlink", LinkOption.NOFOLLOW_LINKS)
            }.getOrNull()
            require(nlink !is Number || nlink.toLong() <= 1L || a.isDirectory) {
                "Shared hardlink in mod folder" }
            if (a.isDirectory) {
                digest.text("D:$relative")
                val children = requireNotNull(node.listFiles()) { "Unreadable mod directory" }
                    .sortedBy { it.name }
                children.forEach { file ->
                    require(file.name != "." && file.name != ".." && !file.name.contains('/')) {
                        "Invalid directory entry" }
                    walk(file, if (relative.isEmpty()) file.name else "$relative/${file.name}", depth + 1)
                }
            } else {
                require(a.isRegularFile && a.size() >= 0L) { "Non-file mod entry" }
                budget[1] += a.size()
                require(budget[1] <= MAX_BYTES) { "Mod data exceeds bounded review" }
                if (aggregate != null) {
                    aggregate[1] += a.size()
                    require(aggregate[1] <= 4L * MAX_BYTES) { "Organization review exceeds total byte limit" }
                }
                digest.text("F:$relative:${a.size()}")
                FileInputStream(node).use { stream ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val amount = stream.read(buffer)
                        if (amount < 0) break
                        digest.update(buffer, 0, amount)
                    }
                }
                val after = attrs(node)
                require(after.isRegularFile && a.size() == after.size() &&
                    a.lastModifiedTime() == after.lastModifiedTime() &&
                    (a.fileKey() == null || a.fileKey() == after.fileKey())) {
                    "Mod contents changed during review" }
            }
        }
        walk(directory, "", 0)
        return hex(digest.digest())
    }

    private fun rootWitness(canonicalRoot: File): String {
        val a = attrs(modsDir)
        require(a.isDirectory && !a.isSymbolicLink) { "Mods root changed" }
        val digest = sha()
        digest.text(canonicalRoot.path)
        digest.text(a.fileKey()?.toString().orEmpty())
        var entries = 0
        fun walk(dir: File, depth: Int) {
            require(depth <= MAX_DEPTH) { "Category nesting exceeds limit" }
            val names = requireNotNull(dir.listFiles()) { "Cannot inspect Mods contents" }
            require(names.map { it.name.lowercase(Locale.ROOT) }.distinct().size == names.size) {
                "Case-folded Mods collision"
            }
            names.sortedBy { it.name }.forEach { file ->
                require(++entries <= MAX_FILES) { "Mod inventory exceeds witness limit" }
                val state = attrs(file)
                require(!state.isSymbolicLink && !state.isOther) { "Linked or special mod root child" }
                digest.text("${file.relativeTo(modsDir).invariantSeparatorsPath}:${state.isDirectory}:${state.isRegularFile}")
                if (state.isDirectory && !File(file, "manifest.json").isFile) walk(file, depth + 1)
            }
        }
        walk(modsDir, 0)
        return hex(digest.digest())
    }

    private fun sourceHashes(sources: List<File>, kind: BulkMoveKind): List<String> {
        if (kind == BulkMoveKind.CATEGORY_CREATE) return listOf(emptyHash())
        val aggregate = longArrayOf(0L, 0L)
        return sources.map { treeHash(it, aggregate) }
    }

    /** Non-mutating preflight. A metadata fingerprint is NOT a filesystem witness. */
    fun review(moves: List<ProfileFolderMove>, inventoryFingerprint: String,
               kind: BulkMoveKind = BulkMoveKind.TOGGLE): BulkFolderReview =
        synchronized(processLock) {
            check(!exists(journal)) { "Unresolved bulk transaction" }
            require(inventoryFingerprint.length == 64 && inventoryFingerprint.all {
                it in "0123456789abcdef" }) { "Invalid inventory fingerprint" }
            val root = root()
            val sources = validateMoves(moves, root, kind)
            val sourceHashes = sourceHashes(sources, kind)
            val witness = rootWitness(root)
            BulkFolderReview(UUID.randomUUID().toString(), inventoryFingerprint, witness,
                moves.toList(), sourceHashes.toList(), kind)
        }

    private fun compareReview(review: BulkFolderReview) {
        require(review.identity !in usedTokens) { "Approval was already consumed" }
        if (review.undoReceiptDigest != null) check(receiptDigest() == review.undoReceiptDigest) { "Undo receipt changed" }
        val root = root()
        val sources = validateMoves(review.moves, root, review.kind)
        check(rootWitness(root) == review.rootWitness &&
            sourceHashes(sources, review.kind) == review.sourceHashes) {
            "Filesystem changed since review" }
    }

    private fun store(plan: BulkFolderReview, retained: Boolean = false) {
        check(!exists(journal)) { "Unresolved bulk transaction" }
        check(privateRoot.isDirectory || privateRoot.mkdirs()) { "Private journal inaccessible" }
        require(PlatformStoragePaths.inspect(privateRoot).safe &&
            !Files.isSymbolicLink(privateRoot.toPath())) { "Unsafe private journal root" }
        val props = Properties().apply {
            setProperty("schema", if (retained || plan.kind != BulkMoveKind.TOGGLE) "2" else "1")
            if (retained || plan.kind != BulkMoveKind.TOGGLE) {
                setProperty("kind", plan.kind.name)
                setProperty("root_key", attrs(modsDir).fileKey()?.toString().orEmpty())
            }
            setProperty("root", root().path)
            setProperty("root_witness", plan.rootWitness)
            setProperty("count", plan.moves.size.toString())
            plan.moves.forEachIndexed { i, move ->
                setProperty("from.$i", move.from)
                setProperty("to.$i", move.to)
                setProperty("hash.$i", plan.sourceHashes[i])
            }
        }
        val temp = File(privateRoot, ".m25-bulk-${UUID.randomUUID()}.tmp")
        try {
            FileOutputStream(temp).use { output ->
                props.store(output, "Rollback-only mod folder journal")
                output.fd.sync()
            }
            check(temp.renameTo(journal)) { "Bulk journal publish refused" }
            check(journal.isFile && !Files.isSymbolicLink(journal.toPath())) {
                "Bulk journal witness unavailable" }
        } finally {
            if (exists(temp)) temp.delete()
        }
    }

    private data class JournalPlan(val moves: List<ProfileFolderMove>, val hashes: List<String>,
                                   val kind: BulkMoveKind, val production: Boolean)
    private fun readJournal(file: File = journal): JournalPlan? {
        if (!PlatformStoragePaths.inspect(privateRoot).safe || !file.isFile ||
            Files.isSymbolicLink(file.toPath()) || file.length() !in 1..16_777_216L) return null
        val props = runCatching { Properties().apply { file.inputStream().use { load(it) } } }
            .getOrNull() ?: return null
        val schema = props.getProperty("schema")
        if (schema !in setOf("1", "2") ||
            props.getProperty("root") != runCatching { root().path }.getOrNull()) return null
        val kind = if (schema == "1") BulkMoveKind.TOGGLE else
            runCatching { BulkMoveKind.valueOf(props.getProperty("kind") ?: "") }.getOrNull() ?: return null
        if (schema == "2" && props.getProperty("root_key") !=
            runCatching { attrs(modsDir).fileKey()?.toString().orEmpty() }.getOrNull()) return null
        val witness = props.getProperty("root_witness") ?: return null
        if (witness.length != 64 || witness.any { it !in "0123456789abcdef" }) return null
        val count = props.getProperty("count")?.toIntOrNull() ?: return null
        if (count !in 1..MAX_STEPS) return null
        val keys = setOf("schema", "root", "root_witness", "count") +
            (if (schema == "2") setOf("kind", "root_key") else emptySet()) +
            (0 until count).flatMap { listOf("from.$it", "to.$it", "hash.$it") }
        if (props.stringPropertyNames() != keys.toSet()) return null
        val moves = (0 until count).map { i ->
            ProfileFolderMove(props.getProperty("from.$i") ?: return null,
                props.getProperty("to.$i") ?: return null)
        }
        val hashes = (0 until count).map { i ->
            (props.getProperty("hash.$i") ?: return null).also {
                if (it.length != 64 || it.any { c -> c !in "0123456789abcdef" }) return null
            }
        }
        if (runCatching {
            validateShape(moves, root(), kind)
            if (kind == BulkMoveKind.CATEGORY_CREATE || kind == BulkMoveKind.CATEGORY_REMOVE)
                require(hashes.single() == emptyHash())
        }.isFailure) return null
        return JournalPlan(moves, hashes, kind, schema == "2")
    }

    private fun receiptDigest(): String {
        require(readJournal(undoReceipt) != null) { "Last organization receipt unavailable or unsafe" }
        return hex(sha().digest(undoReceipt.readBytes()))
    }

    fun hasUndo(): Boolean = synchronized(processLock) { exists(undoReceipt) }

    /** The inverse is reviewed against current inventory and original byte hashes. */
    fun reviewUndo(inventoryFingerprint: String): BulkFolderReview = synchronized(processLock) {
        val previous = requireNotNull(readJournal(undoReceipt)) { "No valid organization undo receipt" }
        val inverse = previous.moves.map { ProfileFolderMove(it.to, it.from) }
        val reversed = review(inverse, inventoryFingerprint, previous.kind.reverse())
        check(reversed.sourceHashes == previous.hashes) { "Folders changed since the operation; undo refused" }
        reversed.copy(undoReceiptDigest = receiptDigest())
    }

    /** Fail closed on a modified file, collision, unreadable folder, or suspicious path. */
    fun recover(): Boolean = recoverInternal(allowOrganization = false)
    fun hasPendingRecovery(): Boolean = synchronized(processLock) {
        !Files.notExists(journal.toPath(), LinkOption.NOFOLLOW_LINKS)
    }
    fun hasInterruptedOrganization(): Boolean = synchronized(processLock) { exists(journal) }
    fun recoverOrganization(): Boolean = recoverInternal(allowOrganization = true)

    private fun recoverInternal(allowOrganization: Boolean): Boolean = synchronized(processLock) {
        if (!exists(journal)) return@synchronized true
        val (moves, hashes, kind, production) = readJournal() ?: return@synchronized false
        if (production && !allowOrganization) return@synchronized false
        val canonicalRoot = runCatching { root() }.getOrNull() ?: return@synchronized false
        if (kind == BulkMoveKind.CATEGORY_CREATE || kind == BulkMoveKind.CATEGORY_REMOVE) {
            val move = moves.single()
            val path = if (kind == BulkMoveKind.CATEGORY_CREATE) move.to else move.from
            val folder = runCatching { child(path, canonicalRoot) }.getOrNull() ?: return@synchronized false
            try {
                if (exists(folder)) {
                    validatePresent(folder, kind)
                    check(treeHash(folder) == hashes.single())
                    if (kind == BulkMoveKind.CATEGORY_CREATE) Files.delete(folder.toPath())
                } else if (kind == BulkMoveKind.CATEGORY_REMOVE) {
                    Files.createDirectory(folder.toPath())
                    check(treeHash(folder) == hashes.single())
                }
                return@synchronized journal.delete() || !exists(journal)
            } catch (_: Exception) { return@synchronized false }
        }
        // Pre-verify the ENTIRE transaction before touching anything.
        val moved = mutableListOf<Boolean>()
        val aggregate = longArrayOf(0L, 0L)
        for ((i, move) in moves.withIndex()) {
            val source = runCatching { child(move.from, canonicalRoot) }.getOrNull()
                ?: return@synchronized false
            val target = runCatching { child(move.to, canonicalRoot) }.getOrNull()
                ?: return@synchronized false
            val old = exists(source)
            val new = exists(target)
            if (old == new) return@synchronized false
            val present = if (old) source else target
            if (runCatching { validatePresent(present, kind); treeHash(present, aggregate) }.getOrNull() != hashes[i])
                return@synchronized false
            moved += new
        }
        for (i in moves.indices.reversed()) {
            if (!moved[i]) continue
            val move = moves[i]
            val source = runCatching { child(move.from, canonicalRoot) }.getOrNull()
                ?: return@synchronized false
            val target = runCatching { child(move.to, canonicalRoot) }.getOrNull()
                ?: return@synchronized false
            if (exists(source) || runCatching { Files.move(target.toPath(), source.toPath()) }.isFailure)
                return@synchronized false
        }
        for ((i, move) in moves.withIndex()) {
            if (runCatching { treeHash(child(move.from, canonicalRoot)) }.getOrNull() != hashes[i])
                return@synchronized false
        }
        return@synchronized journal.delete() || !exists(journal)
    }

    /** Tests can prepare and simulate real process death without catching an injected exception. */
    internal fun prepare(review: BulkFolderReview) = synchronized(processLock) {
        check(recover()) { "Bulk recovery ambiguous; manual inspection required" }
        compareReview(review)
        store(review)
    }

    /** Fixture behavior remains unchanged; production must use the reviewed organization path. */
    fun apply(review: BulkFolderReview, currentInventoryFingerprint: String): Int =
        applyInternal(review, currentInventoryFingerprint, retainUndo = false)

    fun applyOrganization(review: BulkFolderReview, currentInventoryFingerprint: String): Int =
        applyInternal(review, currentInventoryFingerprint, retainUndo = true)

    private fun applyInternal(review: BulkFolderReview, currentInventoryFingerprint: String,
                              retainUndo: Boolean): Int = synchronized(processLock) {
        check(recover()) { "Bulk recovery ambiguous; manual inspection required" }
        check(review.inventoryFingerprint == currentInventoryFingerprint) { "Stale mod inventory" }
        require(retainUndo || review.kind == BulkMoveKind.TOGGLE) { "Fixture supports dot toggles only" }
        compareReview(review)
        if (retainUndo && exists(undoReceipt)) require(undoReceipt.isFile &&
            !Files.isSymbolicLink(undoReceipt.toPath())) { "Unsafe undo receipt" }
        store(review, retained = retainUndo)
        usedTokens.add(review.identity)
        try {
            val canonicalRoot = root()
            review.moves.forEachIndexed { i, move ->
                when (review.kind) {
                    BulkMoveKind.CATEGORY_CREATE -> {
                        val target = child(move.to, canonicalRoot)
                        check(!exists(target))
                        Files.createDirectory(target.toPath())
                        check(treeHash(target) == review.sourceHashes[i])
                    }
                    BulkMoveKind.CATEGORY_REMOVE -> {
                        val source = child(move.from, canonicalRoot)
                        validatePresent(source, review.kind)
                        check(treeHash(source) == review.sourceHashes[i])
                        Files.delete(source.toPath()) // refuses nonempty directories; no recursive removal
                    }
                    else -> {
                        val source = child(move.from, canonicalRoot)
                        val target = child(move.to, canonicalRoot)
                        validatePresent(source, review.kind)
                        check(!exists(target) && treeHash(source) == review.sourceHashes[i]) {
                            "Mod changed during commit"
                        }
                        Files.move(source.toPath(), target.toPath()) // no replacement option
                        check(treeHash(target) == review.sourceHashes[i]) { "Mod bytes changed during move" }
                    }
                }
            }
            if (retainUndo) {
                // Atomic same-directory promotion is the commit point. Before it, recovery rolls
                // back. After it, the complete original journal is the durable undo receipt.
                Files.move(journal.toPath(), undoReceipt.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } else check(journal.delete()) { "Could not finalize mod bulk journal" }
            review.moves.size
        } catch (failure: Exception) {
            check(!retainUndo || exists(journal)) { "MANUAL_REVIEW_REQUIRED: organization commit outcome uncertain" }
            check(recoverInternal(allowOrganization = retainUndo)) { "MANUAL_REVIEW_REQUIRED: bulk rollback could not be proven" }
            throw IllegalStateException("Bulk operation refused; original mod bytes restored", failure)
        }
    }
}
