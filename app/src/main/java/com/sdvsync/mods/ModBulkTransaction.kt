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

internal enum class BulkMoveKind { TOGGLE, PROFILE_TOGGLE, PROFILE_MEMBERSHIP, RELOCATE, CATEGORY_RENAME, CATEGORY_CREATE, CATEGORY_REMOVE;
    val profileRename: Boolean get() = this == PROFILE_TOGGLE || this == PROFILE_MEMBERSHIP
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
    val undoReceiptDigest: String? = null,
    val rootKey: String? = null,
    val provider: String = "DIRECT",
    val manifestFingerprints: List<String> = emptyList()
)

/**
 * M25-03 R2A engine extended by CB-MOD10.
 * One app-private journal covers the whole batch; an uncommitted crash rolls BACK.
 * A successful production operation atomically promotes the journal to the last undo receipt.
 * Byte digests and root direct-child identity are checked before each mutation/recovery.
 */
internal data class FolderPhysicalReview(val root: String, val rootKey: String, val witness: String,
                                         val hashes: List<String>, val manifestFingerprints: List<String> = emptyList())

/** App-private journal stays local; only bounded physical observations and moves travel. */
internal interface FolderTransactionBackend {
    val id: String
    fun rootIdentity(): Pair<String, String>
    fun review(moves: List<ProfileFolderMove>, kind: BulkMoveKind): FolderPhysicalReview
    fun validate(moves: List<ProfileFolderMove>, kind: BulkMoveKind)
    fun commit(review: BulkFolderReview)
    fun rollback(moves: List<ProfileFolderMove>, hashes: List<String>, kind: BulkMoveKind, rootKey: String): Boolean
    fun manifestFingerprints(paths: List<String>): List<String> = error("Provider does not support scoped manifest observation")
    fun inventory(): OrganizationInventory
}

internal class BulkOperationRolledBackException(cause: Exception) :
    IllegalStateException("Bulk operation refused; original mod folders restored", cause)

internal class ModBulkTransaction(private val privateRoot: File, private val modsDir: File,
                                  private val backend: FolderTransactionBackend? = null,
                                  private val manifestParser: (String) -> com.sdvsync.mods.models.ModManifest? = ModManifestParser()::parse) {
    companion object {
        private val processLock = Any()
        private const val MAX_STEPS = ModTreePaths.MAX_MOD_FOLDERS
        private const val MAX_JOURNAL_BYTES = 16_777_216L
        private const val MAX_FILES = 100_000
        private const val MAX_DEPTH = 48
        private const val MAX_BYTES = 1024L * 1024L * 1024L // Fail closed, not partial hashing.
        private const val JOURNAL_NAME = "m25-bulk-transaction.properties"
    }
    private val journal get() = File(privateRoot, JOURNAL_NAME)
    private val undoReceipt get() = File(privateRoot, "cbmod10-last-organization.properties")
    private val usedTokens = mutableSetOf<String>()

    private fun exists(f: File): Boolean = Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)
    // Files.exists alone collapses permission errors into "missing". A mutation
    // boundary must distinguish positively absent from unreadable or unknown.
    private fun physicalExists(f: File): Boolean {
        val path = f.toPath()
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return true
        check(Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) { "Cannot establish folder state" }
        return false
    }
    private fun sha(): MessageDigest = MessageDigest.getInstance("SHA-256")
    private fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        val alphabet = "0123456789abcdef"
        for (byte in bytes) {
            val value = byte.toInt() and 255
            append(alphabet[value ushr 4]); append(alphabet[value and 15])
        }
    }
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

    private fun child(name: String, canonicalRoot: File, cache: ModTreePaths.ResolveCache? = null): File {
        require(modsDir.canonicalFile == canonicalRoot) { "Mods root changed" }
        return ModTreePaths.resolve(modsDir, name, cache)
    }

    private fun visibleCategory(path: String): Boolean = ModTreePaths.valid(path) &&
        !ModTreePaths.disabled(path) && !path.split('/').any { it.endsWith(".disabled", true) }

    /** Check shapes even during recovery, when exactly one side may exist. Empty is a sentinel,
     * never a resolved path or a reference to Mods root. */
    private fun validateShape(moves: List<ProfileFolderMove>, canonicalRoot: File, kind: BulkMoveKind, cache: ModTreePaths.ResolveCache? = null) {
        require(moves.size in 1..MAX_STEPS) { "Bulk size must be 1..$MAX_STEPS" }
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
            child(move.from, canonicalRoot, cache); child(move.to, canonicalRoot, cache)
            require(move.from != move.to)
            when (kind) {
                BulkMoveKind.TOGGLE, BulkMoveKind.PROFILE_TOGGLE -> require(
                    ModTreePaths.toggle(move.from, move.from.substringAfterLast('/').startsWith(".")) == move.to
                ) { "Only exact SMAPI dot toggles are allowed" }
                BulkMoveKind.PROFILE_MEMBERSHIP -> require(ModTreePaths.membershipPair(move.from, move.to)) { "Only exact membership toggles are allowed" }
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
            BulkMoveKind.RELOCATE, BulkMoveKind.PROFILE_TOGGLE, BulkMoveKind.PROFILE_MEMBERSHIP -> require(File(file, "manifest.json").isFile &&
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
                              kind: BulkMoveKind, cache: ModTreePaths.ResolveCache? = null): List<File> {
        validateShape(moves, canonicalRoot, kind, cache)
        val source = moves.filter { it.from.isNotEmpty() }.map { child(it.from, canonicalRoot, cache) }
        val target = moves.filter { it.to.isNotEmpty() }.map { child(it.to, canonicalRoot, cache) }
        source.forEach { validatePresent(it, kind) }
        target.forEach { require(!physicalExists(it)) { "Destination already exists: ${it.name}" } }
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

    /** Rename-only operations never copy/delete asset bytes. Bind the directory inode and bounded
     * exact manifest bytes instead. On storage without an inode witness, retain the original
     * full-content witness. Recovery still refuses a different folder/manifest or occupied target. */
    private fun profileIdentity(directory: File, aggregate: LongArray? = null, scoped: Boolean = false): Pair<String, com.sdvsync.mods.models.ModManifest> {
        validatePresent(directory, BulkMoveKind.PROFILE_TOGGLE)
        val before = attrs(directory)
        require(before.isDirectory && !before.isSymbolicLink)
        val manifest = File(directory, "manifest.json")
        val a = attrs(manifest)
        require(a.isRegularFile && !a.isSymbolicLink && a.size() in 1..262144L) { "Invalid mod manifest witness" }
        val bytes = ByteArray(a.size().toInt())
        FileInputStream(manifest).use { input ->
            java.io.DataInputStream(input).readFully(bytes)
            require(input.read() == -1) { "Manifest changed during review" }
        }
        val after = attrs(manifest)
        val folderAfter = attrs(directory)
        check(after.isRegularFile && a.size() == after.size() && a.lastModifiedTime() == after.lastModifiedTime() &&
            a.fileKey() == after.fileKey() && before.fileKey() == folderAfter.fileKey()) { "Mod identity changed during review" }
        val parsed = requireNotNull(manifestParser(bytes.toString(Charsets.UTF_8))) { "Unreadable mod manifest" }
        val key = before.fileKey()?.toString()?.takeIf { it.isNotBlank() }
        val hash = if (key == null && !scoped) treeHash(directory, aggregate) else hex(sha().apply {
            text(if (scoped) "profile-membership-v1" else "profile-rename-v1")
            text(key.orEmpty())
            if (scoped && key == null) {
                text(before.creationTime().toString()); text(before.lastModifiedTime().toString())
                text(a.creationTime().toString()); text(a.lastModifiedTime().toString()); text(a.size().toString())
                check(before.creationTime() == folderAfter.creationTime() && before.lastModifiedTime() == folderAfter.lastModifiedTime())
            }
            update(bytes)
        }.digest())
        return hash to parsed
    }

    private fun folderWitness(directory: File, kind: BulkMoveKind, aggregate: LongArray? = null): String =
        when (kind) {
            BulkMoveKind.PROFILE_TOGGLE -> profileIdentity(directory, aggregate).first
            BulkMoveKind.PROFILE_MEMBERSHIP -> profileIdentity(directory, aggregate, scoped = true).first
            else -> treeHash(directory, aggregate)
        }

    private fun profileRootWitness(canonical: File, sources: List<File>): String = hex(sha().apply {
        text(canonical.path); text(attrs(modsDir).fileKey()?.toString().orEmpty())
        for (parent in sources.map { requireNotNull(it.parentFile) }.distinct().sortedBy { it.path }) {
            text(parent.relativeTo(modsDir).invariantSeparatorsPath); text(attrs(parent).fileKey()?.toString().orEmpty())
        }
    }.digest())

    private fun sourceHashes(sources: List<File>, kind: BulkMoveKind): List<String> {
        if (kind == BulkMoveKind.CATEGORY_CREATE) return listOf(emptyHash())
        val aggregate = longArrayOf(0L, 0L)
        return sources.map { treeHash(it, aggregate) }
    }

    // These physical-only methods are also used by the fixed-root privileged worker.
    // They never access a journal or caller-controlled private path.
    internal fun physicalRootIdentity(): Pair<String, String> {
        val canonical = root()
        return canonical.path to attrs(modsDir).fileKey()?.toString().orEmpty()
    }

    internal fun physicalReview(moves: List<ProfileFolderMove>, kind: BulkMoveKind): FolderPhysicalReview {
        val canonical = root()
        val cache = if (kind.profileRename) ModTreePaths.ResolveCache() else null
        val sources = validateMoves(moves, canonical, kind, cache)
        if (kind.profileRename) {
            val aggregate = longArrayOf(0L, 0L)
            val identities = sources.map { profileIdentity(it, aggregate, scoped = kind == BulkMoveKind.PROFILE_MEMBERSHIP) }
            val manifests = identities.mapIndexed { i, (_, manifest) ->
                val path = moves[i].from
                ModCompatibility.fingerprint(listOf(com.sdvsync.mods.models.InstalledMod(manifest, path,
                    sources[i].absolutePath, !ModTreePaths.disabled(path) && !path.endsWith(".disabled"))))
            }
            return FolderPhysicalReview(canonical.path, attrs(modsDir).fileKey()?.toString().orEmpty(),
                profileRootWitness(canonical, sources), identities.map { it.first }, manifests)
        }
        val hashes = sourceHashes(sources, kind)
        return FolderPhysicalReview(canonical.path, attrs(modsDir).fileKey()?.toString().orEmpty(),
            rootWitness(canonical), hashes)
    }

    /** Read only the unchanged prerequisites of this operation, never their assets. */
    internal fun physicalManifestFingerprints(paths: List<String>): List<String> {
        require(paths.size in 1..MAX_STEPS && ModTreePaths.disjoint(paths))
        val canonical = root()
        val cache = ModTreePaths.ResolveCache()
        return paths.map { path ->
            val folder = child(path, canonical, cache)
            val (_, manifest) = profileIdentity(folder, scoped = true)
            ModCompatibility.fingerprint(listOf(com.sdvsync.mods.models.InstalledMod(manifest, path, folder.absolutePath,
                !ModTreePaths.disabled(path) && !path.endsWith(".disabled"))))
        }
    }

    fun manifestFingerprints(paths: List<String>): List<String> =
        if (paths.isEmpty()) emptyList() else backend?.manifestFingerprints(paths) ?: physicalManifestFingerprints(paths)

    internal fun physicalValidate(moves: List<ProfileFolderMove>, kind: BulkMoveKind) =
        validateShape(moves, root(), kind, if (kind.profileRename) ModTreePaths.ResolveCache() else null)

    private fun identity() = backend?.rootIdentity() ?: physicalRootIdentity()
    private fun observe(moves: List<ProfileFolderMove>, kind: BulkMoveKind) =
        backend?.review(moves, kind) ?: physicalReview(moves, kind)

    /** Non-mutating preflight. A metadata fingerprint is NOT a filesystem witness. */
    fun review(moves: List<ProfileFolderMove>, inventoryFingerprint: String,
               kind: BulkMoveKind = BulkMoveKind.TOGGLE): BulkFolderReview =
        synchronized(processLock) {
            check(!exists(journal)) { "Unresolved bulk transaction" }
            require(inventoryFingerprint.length == 64 && inventoryFingerprint.all {
                it in "0123456789abcdef" }) { "Invalid inventory fingerprint" }
            val physical = observe(moves, kind)
            BulkFolderReview(UUID.randomUUID().toString(), inventoryFingerprint, physical.witness,
                moves.toList(), physical.hashes.toList(), kind, rootKey = physical.rootKey,
                provider = backend?.id ?: "DIRECT", manifestFingerprints = physical.manifestFingerprints)
        }

    private fun compareReview(review: BulkFolderReview) {
        require(review.identity !in usedTokens) { "Approval was already consumed" }
        if (review.undoReceiptDigest != null) check(receiptDigest() == review.undoReceiptDigest) { "Undo receipt changed" }
        check(review.provider == (backend?.id ?: "DIRECT")) { "Reviewed provider changed" }
        val physical = observe(review.moves, review.kind)
        check(physical.witness == review.rootWitness && physical.hashes == review.sourceHashes &&
            physical.manifestFingerprints == review.manifestFingerprints &&
            (review.rootKey == null || physical.rootKey == review.rootKey)) {
            "Filesystem changed since review" }
    }

    private fun store(plan: BulkFolderReview, retained: Boolean = false) {
        check(!exists(journal)) { "Unresolved bulk transaction" }
        check(privateRoot.isDirectory || privateRoot.mkdirs()) { "Private journal inaccessible" }
        require(PlatformStoragePaths.inspect(privateRoot).safe &&
            !Files.isSymbolicLink(privateRoot.toPath())) { "Unsafe private journal root" }
        val props = Properties().apply {
            val rootIdentity = identity()
            check(plan.rootKey == null || plan.rootKey == rootIdentity.second) { "Mods root changed" }
            setProperty("schema", if (backend != null) "3" else if (retained || plan.kind != BulkMoveKind.TOGGLE) "2" else "1")
            if (backend != null || retained || plan.kind != BulkMoveKind.TOGGLE) {
                setProperty("kind", plan.kind.name)
                setProperty("root_key", rootIdentity.second)
            }
            if (backend != null) setProperty("provider", backend.id)
            setProperty("root", rootIdentity.first)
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
            check(temp.length() in 1..MAX_JOURNAL_BYTES) { "Bulk journal exceeds byte limit" }
            check(temp.renameTo(journal)) { "Bulk journal publish refused" }
            check(journal.isFile && !Files.isSymbolicLink(journal.toPath())) {
                "Bulk journal witness unavailable" }
        } finally {
            if (exists(temp)) temp.delete()
        }
    }

    private data class JournalPlan(val moves: List<ProfileFolderMove>, val hashes: List<String>,
                                   val kind: BulkMoveKind, val production: Boolean, val rootKey: String?)
    private fun readJournal(file: File = journal): JournalPlan? {
        if (!PlatformStoragePaths.inspect(privateRoot).safe || !file.isFile ||
            Files.isSymbolicLink(file.toPath()) || file.length() !in 1..MAX_JOURNAL_BYTES) return null
        val props = runCatching { Properties().apply { file.inputStream().use { load(it) } } }
            .getOrNull() ?: return null
        val schema = props.getProperty("schema")
        if (schema !in setOf("1", "2", "3")) return null
        if (schema == "3") {
            if (backend == null || props.getProperty("provider") != backend.id) return null
        } else if (backend != null) return null
        val currentIdentity = runCatching { identity() }.getOrNull() ?: return null
        if (props.getProperty("root") != currentIdentity.first) return null
        val kind = if (schema == "1") BulkMoveKind.TOGGLE else
            runCatching { BulkMoveKind.valueOf(props.getProperty("kind") ?: "") }.getOrNull() ?: return null
        if (schema != "1" && props.getProperty("root_key") != currentIdentity.second) return null
        val witness = props.getProperty("root_witness") ?: return null
        if (witness.length != 64 || witness.any { it !in "0123456789abcdef" }) return null
        val count = props.getProperty("count")?.toIntOrNull() ?: return null
        if (count !in 1..MAX_STEPS) return null
        val keys = setOf("schema", "root", "root_witness", "count") +
            (if (schema != "1") setOf("kind", "root_key") else emptySet()) +
            (if (schema == "3") setOf("provider") else emptySet()) +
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
            if (backend == null) physicalValidate(moves, kind) else backend.validate(moves, kind)
            if (kind == BulkMoveKind.CATEGORY_CREATE || kind == BulkMoveKind.CATEGORY_REMOVE)
                require(hashes.single() == emptyHash())
        }.isFailure) return null
        return JournalPlan(moves, hashes, kind, schema != "1", props.getProperty("root_key"))
    }

    private fun receiptDigest(): String {
        require(readJournal(undoReceipt) != null) { "Last organization receipt unavailable or unsafe" }
        return hex(sha().digest(undoReceipt.readBytes()))
    }

    fun hasUndo(): Boolean = synchronized(processLock) {
        exists(undoReceipt) && undoProvider() == (backend?.id ?: "DIRECT") &&
            (backend == null || readJournal(undoReceipt) != null)
    }

    /** Only a private journal can choose a provider for recovery; never switch providers mid-commit. */
    fun pendingProvider(): String? = storedProvider(journal)
    fun undoProvider(): String? = storedProvider(undoReceipt)
    fun undoKind(): BulkMoveKind? = synchronized(processLock) { readJournal(undoReceipt)?.kind }
    private fun storedProvider(file: File): String? = synchronized(processLock) {
        if (!exists(file)) return@synchronized null
        if (!file.isFile || Files.isSymbolicLink(file.toPath()) || file.length() !in 1..MAX_JOURNAL_BYTES)
            return@synchronized "UNKNOWN"
        runCatching {
            val props = Properties().apply { file.inputStream().use { load(it) } }
            when (props.getProperty("schema")) {
                "1", "2" -> "DIRECT"
                "3" -> props.getProperty("provider")?.takeIf { it in setOf("ROOT", "SHIZUKU") } ?: "UNKNOWN"
                else -> "UNKNOWN"
            }
        }.getOrDefault("UNKNOWN")
    }

    /** The inverse is reviewed against current inventory and original byte hashes. */
    fun reviewUndo(inventoryFingerprint: String): BulkFolderReview = synchronized(processLock) {
        val previous = requireNotNull(readJournal(undoReceipt)) { "No valid organization undo receipt" }
        val inverse = (if (previous.kind == BulkMoveKind.PROFILE_MEMBERSHIP) previous.moves.asReversed() else previous.moves)
            .map { ProfileFolderMove(it.to, it.from) }
        val reversed = review(inverse, inventoryFingerprint, previous.kind.reverse())
        check(reversed.sourceHashes == if (previous.kind == BulkMoveKind.PROFILE_MEMBERSHIP) previous.hashes.asReversed() else previous.hashes) { "Folders changed since the operation; undo refused" }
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
        val plan = readJournal() ?: return@synchronized false
        val (moves, hashes, kind, production) = plan
        if (production && !allowOrganization) return@synchronized false
        val restored = runCatching {
            if (backend == null) physicalRollback(moves, hashes, kind, plan.rootKey)
            else backend.rollback(moves, hashes, kind, checkNotNull(plan.rootKey))
        }.getOrDefault(false)
        restored && (journal.delete() || !exists(journal))
    }

    internal fun physicalRollback(moves: List<ProfileFolderMove>, hashes: List<String>,
                                  kind: BulkMoveKind, rootKey: String?): Boolean {
        if (moves.size != hashes.size || runCatching { physicalValidate(moves, kind) }.isFailure) return false
        if (rootKey != null && runCatching { physicalRootIdentity().second }.getOrNull() != rootKey) return false
        val canonicalRoot = runCatching { root() }.getOrNull() ?: return false
        val cache = if (kind.profileRename) ModTreePaths.ResolveCache() else null
        if (kind == BulkMoveKind.CATEGORY_CREATE || kind == BulkMoveKind.CATEGORY_REMOVE) {
            val move = moves.single()
            val path = if (kind == BulkMoveKind.CATEGORY_CREATE) move.to else move.from
            val folder = runCatching { child(path, canonicalRoot) }.getOrNull() ?: return false
            try {
                if (physicalExists(folder)) {
                    validatePresent(folder, kind)
                    check(treeHash(folder) == hashes.single())
                    if (kind == BulkMoveKind.CATEGORY_CREATE) Files.delete(folder.toPath())
                } else if (kind == BulkMoveKind.CATEGORY_REMOVE) {
                    Files.createDirectory(folder.toPath())
                    check(treeHash(folder) == hashes.single())
                }
                return true
            } catch (_: Exception) { return false }
        }
        // Pre-verify the ENTIRE transaction before touching anything.
        val moved = mutableListOf<Boolean>()
        val aggregate = longArrayOf(0L, 0L)
        for ((i, move) in moves.withIndex()) {
            val source = runCatching { child(move.from, canonicalRoot, cache) }.getOrNull()
                ?: return false
            val target = runCatching { child(move.to, canonicalRoot, cache) }.getOrNull()
                ?: return false
            val old = physicalExists(source)
            val new = physicalExists(target)
            if (old == new) return false
            val present = if (old) source else target
            if (runCatching { validatePresent(present, kind); folderWitness(present, kind, aggregate) }.getOrNull() != hashes[i])
                return false
            moved += new
        }
        for (i in moves.indices.reversed()) {
            if (!moved[i]) continue
            val move = moves[i]
            val source = runCatching { child(move.from, canonicalRoot, cache) }.getOrNull()
                ?: return false
            val target = runCatching { child(move.to, canonicalRoot, cache) }.getOrNull()
                ?: return false
            if (physicalExists(source) || runCatching { Files.move(target.toPath(), source.toPath()) }.isFailure)
                return false
        }
        for ((i, move) in moves.withIndex()) {
            if (runCatching { folderWitness(child(move.from, canonicalRoot, cache), kind) }.getOrNull() != hashes[i])
                return false
        }
        return true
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

    internal fun physicalCommit(review: BulkFolderReview) {
        val actual = physicalReview(review.moves, review.kind)
        check(actual.witness == review.rootWitness && actual.hashes == review.sourceHashes &&
            (review.rootKey == null || actual.rootKey == review.rootKey)) { "Filesystem changed since review" }
        val canonicalRoot = root()
        val cache = if (review.kind.profileRename) ModTreePaths.ResolveCache() else null
        review.moves.forEachIndexed { i, move ->
            when (review.kind) {
                BulkMoveKind.CATEGORY_CREATE -> {
                    val target = child(move.to, canonicalRoot, cache)
                    check(!physicalExists(target))
                    Files.createDirectory(target.toPath())
                    check(folderWitness(target, review.kind) == review.sourceHashes[i])
                }
                BulkMoveKind.CATEGORY_REMOVE -> {
                    val source = child(move.from, canonicalRoot, cache)
                    validatePresent(source, review.kind)
                    check(folderWitness(source, review.kind) == review.sourceHashes[i])
                    Files.delete(source.toPath()) // refuses nonempty directories; no recursive removal
                }
                else -> {
                    val source = child(move.from, canonicalRoot, cache)
                    val target = child(move.to, canonicalRoot, cache)
                    validatePresent(source, review.kind)
                    check(!physicalExists(target) && folderWitness(source, review.kind) == review.sourceHashes[i]) {
                        "Mod changed during commit"
                    }
                    Files.move(source.toPath(), target.toPath()) // no replacement option
                    check(folderWitness(target, review.kind) == review.sourceHashes[i]) { "Mod identity or bytes changed during move" }
                }
            }
        }
    }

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
            if (backend == null) physicalCommit(review) else backend.commit(review)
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
            throw BulkOperationRolledBackException(failure)
        }
    }
}
