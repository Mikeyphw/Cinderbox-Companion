package com.sdvsync.mods

import android.content.Context
import com.sdvsync.cinderbox.CinderboxInstallationAdapter
import com.sdvsync.installation.GameInstallationAdapter
import com.sdvsync.installation.InstallationCapability
import com.sdvsync.installation.InstallationLocation
import com.sdvsync.cinderbox.CinderboxLabBoundary
import com.sdvsync.BuildConfig
import com.sdvsync.logging.AppLogger
import com.sdvsync.fileaccess.PrivilegedFolderBackend
import com.sdvsync.fileaccess.PrivilegedArchiveBackend
import com.sdvsync.fileaccess.ArchiveWire
import com.sdvsync.local.LocalFolderReadPolicy
import com.sdvsync.local.LocalFolderState
import com.sdvsync.mods.models.InstallResult
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModProfile
import com.sdvsync.util.ZipBudget
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.nio.file.Files
import java.security.DigestInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Manages local mod files in the Mods/ directory.
 * Uses direct java.io.File access (Mods/ is on shared storage, not inside /Android/data/).
 */
class ModFileManager(
    private val context: Context,
    private val parser: ModManifestParser,
    private val modsDir: File,
    internal val installation: GameInstallationAdapter = CinderboxInstallationAdapter
) {
    constructor(context: Context, parser: ModManifestParser) :
        this(context, parser, CinderboxInstallationAdapter)

    constructor(context: Context, parser: ModManifestParser, installation: GameInstallationAdapter) :
        this(context, parser, installation.requireLocation(InstallationLocation.MODS,
            InstallationCapability.MANAGE_MODS), installation)

    companion object {
        private const val TAG = "ModFileManager"
        private const val DISABLED_SUFFIX = ".disabled"
    }

    init {
        check(installation.supports(InstallationCapability.MANAGE_MODS)) {
            "This installation is not a writable mod backend"
        }
        // The existing direct-directory constructor is for isolated fixtures.
        // Non-default adapters must use their own registered location.
        check(installation === CinderboxInstallationAdapter ||
            installation.ownsLocation(InstallationLocation.MODS, modsDir)) {
            "Mod directory does not belong to the selected installation backend"
        }
        if (BuildConfig.CBNX_LAB) CinderboxLabBoundary.requireModsRoot(modsDir)
    }

    private val safety = ModSafety(context.filesDir, modsDir)
    private val profileTransactions = ModProfileTransaction(context.filesDir, modsDir)
    private val batchTransactions = ModBatchTransaction(context.filesDir, modsDir)
    private val bulkTransactions = ModBulkTransaction(context.filesDir, modsDir)
    private var isolatedBulkReview: Pair<ModBulkPreview, BulkFolderReview>? = null
    private var organizationReview: Pair<OrganizationPreview, BulkFolderReview>? = null
    private var organizationReviewEngine: ModBulkTransaction? = null
    private var organizationReviewBackend: FolderTransactionBackend? = null

    private fun archiveBackend(requiredProvider: String? = null): BatchPhysicalBackend {
        if (requiredProvider == "DIRECT") return DirectBatchPhysicalBackend(modsDir)
        if (requiredProvider != null) {
            check(privilegedOrganizationAllowed()) { "Privileged archive access is restricted to Cinderbox Mods" }
            return PrivilegedArchiveBackend(context, requiredProvider).also { it.reviewIdentity() }
        }
        val configured = if (privilegedOrganizationAllowed())
            com.sdvsync.fileaccess.FileAccessDetector(context).getPreferredStrategy()?.uppercase(Locale.ROOT) else null
        if (configured in setOf("ROOT", "SHIZUKU")) return archiveBackend(requireNotNull(configured))
        val direct = DirectBatchPhysicalBackend(modsDir)
        val directAvailable = runCatching { direct.reviewIdentity() }
        if (directAvailable.isSuccess) return direct
        if (privilegedOrganizationAllowed()) for (provider in PrivilegedFolderBackend.candidates(context)) {
            val other = runCatching { archiveBackend(provider) }.getOrNull()
            if (other != null) return other
        }
        throw IllegalStateException("No authorized archive storage provider is available", directAvailable.exceptionOrNull())
    }

    private fun recoverArchiveBatch(): Boolean = runCatching {
        val provider = batchTransactions.pendingProvider() ?: return@runCatching true
        if (provider == "DIRECT") batchTransactions.recover()
        else ModBatchTransaction(context.filesDir, modsDir, archiveBackend(provider)).recover()
    }.getOrDefault(false)

    /** Display-cache notification only. Never used as an installation approval. */
    data class InventoryChange(val revision: Long, val installed: List<InstalledMod>? = null)
    private val _inventoryChanges = MutableStateFlow(InventoryChange(0))
    val inventoryChanges = _inventoryChanges.asStateFlow()

    private fun publishInventoryChange(installed: List<InstalledMod>? = null) {
        _inventoryChanges.update { InventoryChange(it.revision + 1, installed) }
    }

    fun directModsState(): LocalFolderState = LocalFolderReadPolicy.state(modsDir)
    fun isModsDirAccessible(): Boolean = directModsState() == LocalFolderState.READABLE

    /** Independent observation, even when strict inventory or recovery fails. */
    @Synchronized fun scanHealth(): ModHealthReport = ModHealth.scan(modsDir, parser::parse)

    /** Fresh, bounded observation; not a recovery or install-approval pathway. */
    @Synchronized fun scanConflicts(): ConflictScan =
        ModConflictScanner.scan(modsDir, ModHealth.scan(modsDir, parser::parse))

    fun listRetainedSnapshots(): List<ModSnapshot> = safety.list()

    @Synchronized fun restoreSnapshot(id: String): Boolean {
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(profileTransactions.recover()) { "Profile recovery needs manual review" }
        check(safety.recover()) { "An interrupted mod operation needs recovery" }
        val snapshot = safety.list().firstOrNull { it.id == id } ?: return false
        val manifest = requireNotNull(safety.snapshotManifest(id)?.let { parser.parse(it.readText()) }) { "Invalid snapshot manifest" }
        val inventory = scanInventory()
        check(inventory.none { it.manifest.uniqueID.equals(manifest.uniqueID, true) && it.folderName != snapshot.folder }) { "Snapshot would duplicate an installed UniqueID at another location" }
        check(inventory.none { it.folderName == snapshot.folder && !it.manifest.uniqueID.equals(manifest.uniqueID, true) }) { "Snapshot target belongs to another mod" }
        val target = safeFolder(snapshot.folder)
        check(!target.exists() || inventory.any { it.folderName == snapshot.folder }) { "Snapshot target is not a mod" }
        return safety.restore(id).also { if (it) publishInventoryChange() }
    }

    /** A read-only review of all destination changes. ZIP extraction uses existing budgets. */
    @Synchronized fun previewFromZip(zipFile: File, mode: ModReplacementMode = ModReplacementMode.CLEAN_REPLACE,
                                      category: String = "",
                                      replacementOverrides: Map<String, ModReplacementMode> = emptyMap()): ModArchivePreview {
        val temporary = Files.createTempDirectory(context.cacheDir.toPath(), "mod_preview_").toFile()
        try {
            return prepareArchivePlan(zipFile, temporary, mode, category, replacementOverrides).preview
        } finally { temporary.deleteRecursively() }
    }

    private data class ArchivePlan(val preview: ModArchivePreview, val entries: List<BatchModEntry>,
                                   val backend: BatchPhysicalBackend, val transaction: ModBatchTransaction)

    /** One extraction and one identity lookup per review or commit, with the same staged sources. */
    private fun prepareArchivePlan(zipFile: File, temporary: File, mode: ModReplacementMode,
                                   category: String, replacementOverrides: Map<String, ModReplacementMode>,
                                   requiredProvider: String? = null): ArchivePlan {
        val overrides = replacementOverrides.toSortedMap()
        require(overrides.size <= 128 && overrides.keys.all {
            it.isNotBlank() && it == it.lowercase(Locale.ROOT) && it.toByteArray(Charsets.UTF_8).size <= 256 &&
                it.none { char -> char.isISOControl() }
        }) { "Invalid per-manifest replacement choices" }
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(profileTransactions.recover()) { "Profile recovery needs manual review" }
        check(safety.recover()) { "An interrupted mod operation needs manual recovery" }
        val backend = archiveBackend(requiredProvider)
        val remote = backend as? PrivilegedArchiveBackend
        val transaction = ModBatchTransaction(context.filesDir, modsDir, backend)
        val storageBinding = transaction.storageBinding()
        val digest = extractZip(zipFile, temporary)
        val manifests = temporary.walkTopDown().filter { it.isFile &&
            it.name.equals("manifest.json", ignoreCase = true) }.toList()
            .sortedBy { it.relativeTo(temporary).invariantSeparatorsPath }
        require(manifests.isNotEmpty()) { "No mod manifests in archive" }
        require(manifests.all { it.name == "manifest.json" }) { "Archive manifests must be named manifest.json" }
        require(manifests.all { it.length() in 1..262144L }) { "Manifest exceeds size limit" }
        val ids = mutableSetOf<String>()
        val targets = mutableSetOf<String>()
        val sourceFolders = manifests.map { requireNotNull(it.parentFile) }
        val canonicalSources = sourceFolders.map { it.canonicalFile }
        check(canonicalSources.distinct().size == canonicalSources.size &&
            canonicalSources.none { parent -> canonicalSources.any { it != parent &&
                it.path.startsWith(parent.path + File.separator) } }) {
            "Nested or repeated mod manifests in archive are ambiguous"
        }
        // Establish archive validity before consulting the installed inventory.
        val incomingManifests = manifests.map { manifestFile ->
            val relative = manifestFile.relativeTo(temporary).invariantSeparatorsPath
            val manifest = requireNotNull(parser.parse(manifestFile.readText())) {
                "Invalid archive manifest: $relative"
            }
            require(ids.add(manifest.uniqueID.lowercase(Locale.ROOT))) { "Duplicate mod ID in archive: ${manifest.uniqueID}" }
            manifestFile to manifest
        }
        // A preview must never rename legacy disabled folders.
        val inventory = try { scanInventoryForReview(ids, remote) } catch (e: Exception) {
            throw IllegalStateException("Installed Mods inventory: ${e.message ?: "inspection failed"}. Open Mod health to diagnose.", e)
        }
        val currentMods = inventory.mods
        val destinationCategory = remote?.category(category) ?: ModTreePaths.category(modsDir, category)
        val changes = incomingManifests.map { (manifestFile, manifest) ->
            val source = requireNotNull(manifestFile.parentFile)
            val name = source.name.takeIf { it != temporary.name }
                ?: manifest.name.replace(Regex("[^a-zA-Z0-9._\\- ]"), "")
            val matches = currentMods.filter { it.manifest.uniqueID.equals(manifest.uniqueID, true) }
            require(matches.size <= 1) { "Duplicate installed mod ID: ${manifest.uniqueID}" }
            val newName = if (destinationCategory.isEmpty()) name else "$destinationCategory/$name"
            val relative = matches.singleOrNull()?.folderName ?: newName
            val observation = remote?.inspect(relative)
            val target = if (remote == null) safeFolder(relative) else File(modsDir, relative)
            val exists = observation?.exists ?: target.exists()
            require(targets.add(relative.lowercase(Locale.ROOT))) { "Conflicting destinations in archive" }
            check(!exists || matches.isNotEmpty()) { "Different mod already occupies ${target.name}" }
            check(remote != null || !exists || target.isDirectory) { "Invalid existing mod directory" }
            val entryMode = overrides[manifest.uniqueID.lowercase(Locale.ROOT)] ?: mode
            if (exists && entryMode == ModReplacementMode.MERGE_FILES) {
                if (observation != null) observation.validateMerge(source) else transaction.validateMergeShape(target, source)
            }
            // Do not follow symbolic links inside the target or inside staging.
            var originalEntries = 0
            val original = observation?.files ?: if (target.isDirectory) target.walkTopDown().onEnter { folder ->
                require(!Files.isSymbolicLink(folder.toPath())) { "Mod contains a symlink" }; true
            }.onFail { file, _ -> error("Unreadable replacement target: ${file.relativeTo(target)}") }
                .onEach { file ->
                    require(++originalEntries <= 250_000 &&
                        (!file.isDirectory || file.relativeTo(modsDir).invariantSeparatorsPath.split('/').size <= 48)) {
                        "Replacement target exceeds scan limit"
                    }
                    require(!Files.isSymbolicLink(file.toPath()) && (file.isFile || file.isDirectory)) { "Unsafe mod entry" }
                    require(file == target || !file.name.equals("manifest.json", true) ||
                        (file.parentFile == target && file.name == "manifest.json" && file.isFile)) {
                        "Cannot replace $relative: it contains an invalid or nested manifest"
                    }
                }.filter { it.isFile }.map { it.relativeTo(target).invariantSeparatorsPath }
                .toSet() else emptySet()
            val incoming = source.walkTopDown().filter { it.isFile }.map {
                require(!Files.isSymbolicLink(it.toPath())) { "Archive contains a symlink" }
                it.relativeTo(source).invariantSeparatorsPath
            }.toSet()
            val preserved = setOf("config.json")
            ModReviewChange(manifest.name, manifest.uniqueID, relative,
                if (!exists) "ADD" else if (entryMode == ModReplacementMode.MERGE_FILES) "MERGE" else "REPLACE",
                (incoming - original).size, ((incoming intersect original) - preserved).size,
                if (entryMode == ModReplacementMode.MERGE_FILES) 0 else ((original - incoming) - preserved).size)
        }
        require(ModTreePaths.disjoint(changes.map { it.folder })) { "Overlapping destinations" }
        require(overrides.keys.all { id -> changes.any { it.action != "ADD" && it.uniqueId.lowercase(Locale.ROOT) == id } }) {
            "Replacement override does not identify an existing mod in the archive"
        }
        val preview = ModArchivePreview(digest, changes,
            transaction.destinationFingerprint(changes.map { it.folder }), mode, destinationCategory, overrides,
            incomingManifests.map { it.second }, inventory.warning, storageBinding, backend.id)
        check(transaction.storageBinding() == storageBinding) { "Archive storage changed while reviewing" }
        val entries = changes.zip(sourceFolders).map { (change, source) ->
            BatchModEntry(change.folder, source, overrides[change.uniqueId.lowercase(Locale.ROOT)] ?: mode)
        }
        return ArchivePlan(preview, entries, backend, transaction)
    }

    /**
     * Scan the Mods/ directory and parse all installed mods.
     */
    @Synchronized fun listInstalledMods(): List<InstalledMod> {
        // Do not recover or migrate anything until the actual Mods root is readable.
        when (LocalFolderReadPolicy.state(modsDir)) {
            LocalFolderState.MISSING -> {
                check(!bulkTransactions.hasPendingRecovery() &&
                    !batchTransactions.hasPendingRecovery() && !profileTransactions.hasPendingRecovery() &&
                    !safety.hasPendingRecovery()) { "Mods folder missing with pending recovery. Review existing transactions." }
                return emptyList()
            }
            LocalFolderState.READABLE -> Unit
            else -> error("Cannot read the Cinderbox Mods directory. Check direct file access.")
        }
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(profileTransactions.recover()) { "Profile recovery needs manual review" }

        // Preserve legacy .disabled migration without moving the containing category.
        check(safety.recover()) { "An interrupted mod operation needs recovery" }
        val folders = ModTreePaths.manifests(modsDir)
        for (folder in folders) {
            if (folder.name.endsWith(DISABLED_SUFFIX) && !folder.name.startsWith(".")) {
                val relative = ModTreePaths.relative(modsDir, folder)
                val parent = relative.substringBeforeLast('/', "")
                val leaf = ".${folder.name.removeSuffix(DISABLED_SUFFIX)}"
                val target = safeFolder(if (parent.isEmpty()) leaf else "$parent/$leaf")
                if (!target.exists()) folder.renameTo(target)
            }
        }
        return scanInventory()
    }

    /** Optional catalog badges: read-only observation, no recovery, migrations or mod writes. */
    @Synchronized fun observeInstalledModsForCatalog(): List<InstalledMod> = scanInventory(withSize = false)

    private fun scanInventory(withSize: Boolean = true): List<InstalledMod> =
        ModTreePaths.manifests(modsDir).map { folder ->
            requireNotNull(parseMod(folder, withSize)) { "Unreadable or invalid installed manifest: ${ModTreePaths.relative(modsDir, folder)}/manifest.json" }
        }.sortedBy { it.manifest.name.lowercase(Locale.ROOT) }

    private data class ReviewInventory(val mods: List<InstalledMod>, val warning: String?)

    /** Keep the strict bulk/profile inventory separate from destination-scoped installation. */
    private fun scanInventoryForReview(incomingIds: Set<String>, remote: PrivilegedArchiveBackend? = null): ReviewInventory {
        val mods = mutableListOf<InstalledMod>()
        val problems = mutableListOf<String>()
        val rows = remote?.reviewManifests() ?: ModTreePaths.reviewManifests(modsDir).map { candidate ->
            ArchiveWire.ManifestRow(candidate.file.relativeTo(modsDir).invariantSeparatorsPath,
                candidate.validLayout, candidate.file.readText())
        }
        for (candidate in rows) {
            val relative = candidate.path
            val text = candidate.text
            val manifest = parser.parse(text)
            val identity = manifest?.uniqueID ?: parser.readUniqueId(text)
            if (!candidate.valid || manifest == null) {
                require(identity == null || identity.lowercase(Locale.ROOT) !in incomingIds) {
                    "Incoming mod identity conflicts with an invalid or misplaced installed manifest: $relative"
                }
                problems += relative
                continue
            }
            val path = relative.substringBeforeLast('/', "")
            require(ModTreePaths.valid(path))
            val folder = File(modsDir, path)
            mods += InstalledMod(manifest = manifest, folderName = path, folderPath = folder.absolutePath,
                enabled = !ModTreePaths.disabled(path) && !folder.name.endsWith(DISABLED_SUFFIX),
                installedAt = if (remote == null) File(modsDir, relative).lastModified() else 0L, fileSize = 0L)
        }
        val warning = problems.takeIf { it.isNotEmpty() }?.let {
            "${it.size} unrelated installed manifest(s) could not be used. They will not be changed. " +
                "Check Mod health: " + it.sorted().take(3).joinToString()
        }
        return ReviewInventory(mods, warning)
    }

    /** Queue ordering and exact update identity need manifests, not asset validation. */
    @Synchronized fun observeInstalledModsForInstallReview(incomingIds: Set<String>, provider: String? = null): List<InstalledMod> =
        scanInventoryForReview(incomingIds.map { it.lowercase(Locale.ROOT) }.toSet(),
            archiveBackend(provider) as? PrivilegedArchiveBackend).mods

    private fun parseMod(folder: File, withSize: Boolean = true): InstalledMod? {
        val manifestFile = File(folder, "manifest.json")
        if (!manifestFile.exists()) return null
        val manifest = parser.parse(manifestFile.readText()) ?: return null
        val relative = ModTreePaths.relative(modsDir, folder)
        val enabled = !ModTreePaths.disabled(relative) && !folder.name.endsWith(DISABLED_SUFFIX)
        return InstalledMod(manifest = manifest, folderName = relative, folderPath = folder.absolutePath,
            enabled = enabled, installedAt = manifestFile.lastModified(),
            fileSize = if (withSize) folder.walk().filter { it.isFile }.sumOf { it.length() } else 0L)
    }

    /** Journaled before the first rename; recovery reverses interrupted profile changes. */
    @Synchronized fun applyProfileSafely(profile: ModProfile, expectedFingerprint: String): Int {
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(profileTransactions.recover()) { "Profile recovery needs manual review" }
        check(safety.recover()) { "An interrupted mod operation needs recovery" }
        val current = listInstalledMods()
        val preview = ModCompatibility.preview(current, profile)
        check(preview.fingerprint == expectedFingerprint) {
            "Mod folders changed since profile review. Please review again"
        }
        check(preview.blockers.isEmpty()) {
            preview.blockers.joinToString("; ") { it.message }
        }
        // Preflight the validated direct children, then journal before the first rename.
        for (step in preview.steps) {
            val from = safeFolder(step.fromFolder)
            val to = safeFolder(step.toFolder)
            check(from.isDirectory && !Files.isSymbolicLink(from.toPath()) && !to.exists()) {
                "Profile rename collision: ${step.name}"
            }
        }
        return profileTransactions.apply(preview.steps.map {
            ProfileFolderMove(it.fromFolder, it.toFolder)
        }).also { if (it > 0) publishInventoryChange() }
    }

    private val profileSwitches get() = ProfileSwitchStore(context.noBackupFilesDir, modsDir)
    private val profileConfigs get() = ProfileConfigVault(context.noBackupFilesDir, modsDir)

    @Synchronized fun previousLoadout(): ProfileSwitchReceipt? = profileSwitches.read()

    private fun applyReviewedLoadoutMoves(preview: ModProfilePreview): Int {
        check(preview.blockers.isEmpty())
        for (step in preview.steps) {
            val from = safeFolder(step.fromFolder)
            val to = safeFolder(step.toFolder)
            check(from.isDirectory && !Files.isSymbolicLink(from.toPath()) &&
                !Files.exists(to.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) { "Profile rename collision" }
        }
        return profileTransactions.apply(preview.steps.map { ProfileFolderMove(it.fromFolder, it.toFolder) })
            .also { if (it > 0) publishInventoryChange() }
    }

    @Synchronized fun switchReviewedLoadout(plan: LoadoutPlan, stopped: Boolean, observation: GameSessionObservation): Int {
        check(ModOrganization.permitsReviewedWrite(stopped, observation)) { "Stop the game and explicitly acknowledge before switching" }
        recoverBeforeOrganization()
        val current = observeInstalledModsForCatalog()
        val fresh = AdvancedLoadoutPolicy.plan(plan.target, current, includeRequired = false, omitMissing = false)
        check(plan.canSwitch && fresh.canSwitch && fresh.preview == plan.preview) { "Loadout or inventory changed; review again" }
        if (fresh.preview.steps.isEmpty()) return 0
        val receipt = profileSwitches.prepare(current, fresh)
        val count = applyReviewedLoadoutMoves(fresh.preview)
        check(receipt.status(observeInstalledModsForCatalog()) == "UNDO_AVAILABLE") { "Switch postimage changed; inspect Mods" }
        return count
    }

    @Synchronized fun undoReviewedLoadout(receipt: ProfileSwitchReceipt, plan: LoadoutPlan,
                                          stopped: Boolean, observation: GameSessionObservation): Int {
        check(ModOrganization.permitsReviewedWrite(stopped, observation)) { "Stop the game and explicitly acknowledge before undo" }
        recoverBeforeOrganization()
        val current = observeInstalledModsForCatalog()
        check(profileSwitches.read() == receipt && receipt.status(current) == "UNDO_AVAILABLE") { "Previous switch no longer matches Mods" }
        val fresh = AdvancedLoadoutPolicy.plan(receipt.rollbackProfile(), current, false, false)
        check(plan.canSwitch && fresh.canSwitch && fresh.preview == plan.preview &&
            AdvancedLoadoutPolicy.ids(plan.target) == receipt.oldIds) { "Rollback review changed or dependencies no longer permit it" }
        val count = applyReviewedLoadoutMoves(fresh.preview)
        check(receipt.status(observeInstalledModsForCatalog()) == "ORIGINAL_LOADOUT") { "Rollback postimage changed; inspect Mods" }
        return count
    }

    @Synchronized fun profileConfigBackups(): List<ProfileConfigBackup> = profileConfigs.list()

    @Synchronized fun captureProfileConfigs(profile: ModProfile): ProfileConfigBackup =
        profileConfigs.capture(profile, observeInstalledModsForCatalog())

    @Synchronized fun previewProfileConfig(snapshotId: String, uid: String): ProfileConfigReview =
        profileConfigs.preview(snapshotId, uid, observeInstalledModsForCatalog())

    @Synchronized fun restoreProfileConfig(review: ProfileConfigReview, stopped: Boolean, observation: GameSessionObservation) {
        check(ModOrganization.permitsReviewedWrite(stopped, observation)) { "Stop the game before config restore" }
        recoverBeforeOrganization()
        profileConfigs.restore(review, observeInstalledModsForCatalog())
    }

    @Synchronized fun removeProfileConfigBackup(id: String) = profileConfigs.remove(id)

    /**
     * R2B: explicit selection gets a fresh physical-byte witness from the actual Mods root.
     * This method NEVER applies folder moves. Legacy *.disabled migrations are deliberately
     * excluded: normal listInstalledMods() may migrate them, so it is NOT used here.
     * A filesystem witness is informative evidence, not user approval for a live write.
     */
    /** Read without migrating legacy names or walking arbitrary mod file trees. */
    private fun scanBulkInventoryNoMigrations(): List<InstalledMod> {
        // No legacy renames; recursive inventory validates bounds, links and manifest readback.
        return scanInventory(withSize = false)
    }

    @Synchronized fun previewBulkWithWitness(requestedIds: Set<String>, enable: Boolean, production: Boolean = false): ModBulkPreview {
        isolatedBulkReview = null
        check(bulkTransactions.recover()) { "Bulk recovery needs manual inspection" }
        check(recoverArchiveBatch()) { "Batch recovery needs manual inspection" }
        check(profileTransactions.recover()) { "Profile recovery needs manual inspection" }
        check(safety.recover()) { "Mod operation recovery needs manual inspection" }
        val current = scanBulkInventoryNoMigrations()
        val preview = ModSelectionPolicy.preview(current, requestedIds, enable,
            maxInventory = if (production) 4096 else ModSelectionPolicy.MAX_SELECTION).copy(productionInventory = production)
        if (preview.blockers.isNotEmpty() || preview.steps.isEmpty()) return preview
        val physical = bulkTransactions.review(preview.steps.map {
            ProfileFolderMove(it.fromFolder, it.toFolder)
        }, preview.inventoryFingerprint)
        // Include the WHOLE source-byte witness; rootWitness alone only covers names/types.
        // Delimit fields to avoid ambiguous encodings; never persist/display paths or bytes.
        val reviewBytes = buildString {
            append(physical.rootWitness); append('\u0000')
            append(physical.inventoryFingerprint); append('\u0000')
            physical.moves.forEachIndexed { index, move ->
                append(move.from); append('\u0000'); append(move.to); append('\u0000')
                append(physical.sourceHashes[index]); append('\u0000')
            }
        }.toByteArray(Charsets.UTF_8)
        val proof = java.security.MessageDigest.getInstance("SHA-256")
            .digest(reviewBytes).joinToString("") { "%02x".format(it) }
        val preparedBulk = preview.copy(filesystemWitness = proof)
        isolatedBulkReview = preparedBulk to physical
        return preparedBulk
    }

    /**
     * M25-03 R2C: isolated instrumentation fixture ONLY, never the real game Mods root.
     * Requires the exact review object owned by this manager; every attempt consumes it.
     */
    @Synchronized internal fun commitIsolatedBulkFixture(approved: ModBulkPreview): Int {
        val held = isolatedBulkReview ?: error("No approved isolated fixture review")
        isolatedBulkReview = null
        check(approved === held.first && !approved.productionInventory) { "Approval identity changed" }
        check(approved.blockers.isEmpty() && approved.steps.isNotEmpty() &&
            approved.filesystemWitness != null) { "Blocked or unverified approval" }
        val cachePath = context.cacheDir.canonicalFile.toPath()
        val rootPath = modsDir.canonicalFile.toPath()
        check(modsDir.name == "Mods" && rootPath.startsWith(cachePath) &&
            rootPath != cachePath &&
            com.sdvsync.local.PlatformStoragePaths.inspect(modsDir).safe &&
            !Files.isSymbolicLink(modsDir.toPath())) {
            "Production bulk writes remain disabled; cache fixtures only"
        }
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Batch recovery requires manual inspection" }
        check(profileTransactions.recover()) { "Profile recovery requires manual inspection" }
        check(safety.recover()) { "Safety recovery requires manual inspection" }
        val now = ModSelectionPolicy.preview(scanBulkInventoryNoMigrations(),
            approved.selectedIds.toSet(), approved.intendedEnable)
        check(now.blockers.isEmpty() && now.steps == approved.steps &&
            now.selectedIds == approved.selectedIds &&
            now.inventoryFingerprint == approved.inventoryFingerprint) {
            "Mod inventory or intended operation changed since review"
        }
        check(held.second.moves == now.steps.map {
            ProfileFolderMove(it.fromFolder, it.toFolder)
        }) { "Filesystem transaction differs from reviewed selection" }
        return bulkTransactions.apply(held.second, now.inventoryFingerprint)
    }

    private fun recoverBeforeOrganization() {
        check(bulkTransactions.recover()) { "Interrupted organization requires stopped-game recovery in Organize" }
        check(recoverArchiveBatch()) { "Batch recovery requires manual inspection" }
        check(profileTransactions.recover()) { "Profile recovery requires manual inspection" }
        check(safety.recover()) { "Mod operation recovery requires manual inspection" }
    }

    private fun requireProductionOrganization(stopped: Boolean, observation: GameSessionObservation) {
        check(!BuildConfig.CBNX_LAB && installation.ownsLocation(InstallationLocation.MODS, modsDir)) {
            "Production organization is unavailable in the isolated lab"
        }
        check(ModOrganization.permitsReviewedWrite(stopped, observation)) {
            "Fully close Cinderbox and Stardew Valley before changing mod folders"
        }
    }

    @Synchronized fun organizationRecoveryPending(): Boolean = bulkTransactions.hasInterruptedOrganization()

    @Synchronized fun recoverInterruptedOrganization(stopped: Boolean, observation: GameSessionObservation) {
        requireProductionOrganization(stopped, observation)
        organizationReview = null
        isolatedBulkReview = null
        val provider = bulkTransactions.pendingProvider() ?: return
        val (engine, _) = organizationEngine(provider)
        check(engine.recoverOrganization()) { "Recovery could not be verified; inspect original and destination folders manually" }
        publishInventoryChange()
    }

    private fun privilegedOrganizationAllowed(): Boolean = !BuildConfig.CBNX_LAB &&
        installation === CinderboxInstallationAdapter &&
        modsDir.absolutePath == com.sdvsync.cinderbox.CinderboxPaths.MODS_DIR

    private fun organizationEngine(provider: String): Pair<ModBulkTransaction, FolderTransactionBackend?> {
        if (provider == "DIRECT") return bulkTransactions to null
        check(privilegedOrganizationAllowed()) { "Privileged organization requires the fixed Cinderbox Mods root" }
        val backend = PrivilegedFolderBackend.create(context, provider)
        return ModBulkTransaction(context.filesDir, modsDir, backend) to backend
    }

    private fun inventoryFor(engine: ModBulkTransaction, backend: FolderTransactionBackend?): OrganizationInventory =
        if (backend == null) OrganizationInventory(ModTreePaths.categories(modsDir),
            scanBulkInventoryNoMigrations(), engine.hasUndo())
        else backend.inventory().copy(hasUndo = engine.hasUndo())

    private fun selectOrganization(requiredProvider: String? = null): Triple<ModBulkTransaction, FolderTransactionBackend?, OrganizationInventory> {
        if (requiredProvider != null) {
            val (engine, backend) = organizationEngine(requiredProvider)
            return Triple(engine, backend, inventoryFor(engine, backend))
        }
        val configured = if (privilegedOrganizationAllowed())
            com.sdvsync.fileaccess.FileAccessDetector(context).getPreferredStrategy()
                ?.uppercase(java.util.Locale.ROOT) else null
        fun tryProvider(provider: String): Triple<ModBulkTransaction, FolderTransactionBackend?, OrganizationInventory>? =
            runCatching {
                val (engine, backend) = organizationEngine(provider)
                Triple(engine, backend, inventoryFor(engine, backend))
            }.getOrNull()
        if (configured in setOf("ROOT", "SHIZUKU") && configured != null)
            tryProvider(configured)?.let { return it }
        // A direct readable but non-writable folder must use the authorized provider.
        val direct = runCatching {
            check(modsDir.isDirectory && modsDir.canWrite()) { "Direct write access unavailable" }
            inventoryFor(bulkTransactions, null)
        }
        direct.getOrNull()?.let { return Triple(bulkTransactions, null, it) }
        if (privilegedOrganizationAllowed()) for (provider in PrivilegedFolderBackend.candidates(context)) {
            val selected = tryProvider(provider)
            if (selected != null) return selected
        }
        throw IllegalStateException("No transaction-capable Mods provider could inspect a complete inventory", direct.exceptionOrNull())
    }

    @Synchronized fun organizationInventory(): OrganizationInventory {
        recoverBeforeOrganization()
        val inventory = selectOrganization().third
        val previous = bulkTransactions.undoProvider()
        return inventory.copy(hasUndo = inventory.hasUndo ||
            (privilegedOrganizationAllowed() && previous != null && previous in PrivilegedFolderBackend.candidates(context)))
    }

    private fun physicalWitness(review: BulkFolderReview): String {
        val value = buildString {
            append(review.kind.name); append('\u0000')
            append(review.inventoryFingerprint); append('\u0000'); append(review.rootWitness)
            review.moves.forEachIndexed { i, move ->
                append('\u0000'); append(move.from); append('\u0000'); append(move.to)
                append('\u0000'); append(review.sourceHashes[i])
            }
        }
        return java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    @Synchronized fun previewOrganization(request: OrganizationRequest): OrganizationPreview {
        organizationReview = null
        isolatedBulkReview = null
        recoverBeforeOrganization()
        val provider = if (request.action == OrganizationAction.UNDO)
            requireNotNull(bulkTransactions.undoProvider()) { "No valid undo receipt" } else null
        val (engine, backend, inventory) = selectOrganization(provider)
        val current = inventory.installed
        ModOrganization.validateInventory(current)
        val fingerprint = ModCompatibility.fingerprint(current)
        val physical = if (request.action == OrganizationAction.UNDO) engine.reviewUndo(fingerprint)
            else {
                val (kind, moves) = ModOrganization.plan(request, current, inventory.categories)
                engine.review(moves, fingerprint, kind)
            }
        if (request.action == OrganizationAction.UNDO) ModOrganization.validateUndo(physical.kind, physical.moves, current)
        val preview = OrganizationPreview(request, physical.moves.map { OrganizationStep(it.from, it.to) },
            ModOrganization.affectedMods(physical.moves, current), fingerprint, physicalWitness(physical), physical.provider)
        organizationReview = preview to physical
        organizationReviewEngine = engine
        organizationReviewBackend = backend
        return preview
    }

    @Synchronized fun commitOrganization(approved: OrganizationPreview, stopped: Boolean,
                                          observation: GameSessionObservation): Int {
        requireProductionOrganization(stopped, observation)
        return commitOrganizationReview(approved)
    }

    /** Tests exercise exactly the production commit mechanics against cache fixtures only. */
    @Synchronized internal fun commitOrganizationFixture(approved: OrganizationPreview): Int {
        val cache = context.cacheDir.canonicalFile.toPath()
        val target = modsDir.canonicalFile.toPath()
        check(modsDir.name == "Mods" && target != cache && target.startsWith(cache) &&
            com.sdvsync.local.PlatformStoragePaths.inspect(modsDir).safe) { "Organization fixture only" }
        return commitOrganizationReview(approved)
    }

    private fun commitOrganizationReview(approved: OrganizationPreview): Int {
        val held = organizationReview ?: error("No reviewed organization operation")
        val engine = checkNotNull(organizationReviewEngine)
        val backend = organizationReviewBackend
        organizationReview = null
        organizationReviewEngine = null
        organizationReviewBackend = null
        check(approved === held.first) { "Organization approval changed; review again" }
        recoverBeforeOrganization()
        val inventory = inventoryFor(engine, backend)
        val current = inventory.installed
        ModOrganization.validateInventory(current)
        val fingerprint = ModCompatibility.fingerprint(current)
        check(fingerprint == approved.inventoryFingerprint && physicalWitness(held.second) == approved.filesystemWitness) {
            "Inventory changed; review again"
        }
        if (approved.request.action != OrganizationAction.UNDO) {
            val (kind, moves) = ModOrganization.plan(approved.request, current, inventory.categories)
            check(kind == held.second.kind && moves == held.second.moves) { "Organization plan changed" }
        }
        if (approved.request.action == OrganizationAction.UNDO)
            ModOrganization.validateUndo(held.second.kind, held.second.moves, current)
        return engine.applyOrganization(held.second, fingerprint).also { if (it > 0) publishInventoryChange() }
    }

    @Synchronized fun commitReviewedSelection(approved: ModBulkPreview, stopped: Boolean,
                                              observation: GameSessionObservation): Int {
        requireProductionOrganization(stopped, observation)
        val held = isolatedBulkReview ?: error("No reviewed bulk selection")
        isolatedBulkReview = null
        check(approved === held.first && approved.productionInventory && approved.blockers.isEmpty() &&
            approved.steps.isNotEmpty() && approved.filesystemWitness != null) { "Review is stale or blocked" }
        recoverBeforeOrganization()
        val current = scanBulkInventoryNoMigrations()
        ModOrganization.validateInventory(current)
        val now = ModSelectionPolicy.preview(current, approved.selectedIds.toSet(), approved.intendedEnable, 4096)
        check(now.blockers.isEmpty() && now.steps == approved.steps && now.selectedIds == approved.selectedIds &&
            now.inventoryFingerprint == approved.inventoryFingerprint &&
            held.second.moves == now.steps.map { ProfileFolderMove(it.fromFolder, it.toFolder) }) {
            "Mod inventory or intended operation changed since review"
        }
        return bulkTransactions.applyOrganization(held.second, now.inventoryFingerprint).also { if (it > 0) publishInventoryChange() }
    }

    @Synchronized fun enableMod(folderName: String): Boolean {
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(profileTransactions.recover()) { "Profile recovery needs manual review" }
        check(safety.recover()) { "An interrupted mod operation needs recovery" }
        check(scanInventory(withSize = false).any { it.folderName == folderName }) { "Not a mod folder" }
        val target = ModTreePaths.toggle(folderName, true)
        return if (target == folderName) true else renameMod(folderName, target)
    }

    @Synchronized fun disableMod(folderName: String): Boolean {
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(profileTransactions.recover()) { "Profile recovery needs manual review" }
        check(safety.recover()) { "An interrupted mod operation needs recovery" }
        check(scanInventory(withSize = false).any { it.folderName == folderName }) { "Not a mod folder" }
        val target = ModTreePaths.toggle(folderName, false)
        return if (target == folderName) true else renameMod(folderName, target)
    }

    /** Resolve a validated Mods-relative path, never a caller-supplied absolute path. */
    private fun safeFolder(name: String): File = ModTreePaths.resolve(modsDir, name)

    private fun renameMod(from: String, to: String): Boolean {
        val target = safeFolder(to)
        if (target.exists()) return false
        val source = safeFolder(from)
        check(File(source, "manifest.json").isFile) { "Not a mod folder" }
        return source.renameTo(target).also { if (it) publishInventoryChange() }
    }

    data class RemovalReview internal constructor(val folder: String, val uniqueId: String,
        val version: String, val provider: String, val storageBinding: String, val existingDigest: String)

    /** Display-only privileged inventory; never feed it into direct-only bulk/profile transactions. */
    @Synchronized fun listInstalledModsForDisplay(): List<InstalledMod> {
        check(recoverArchiveBatch()) { "Mod transaction recovery requires manual inspection" }
        val backend = runCatching { archiveBackend() }.getOrElse { failure ->
            // Reading a known accessible folder does not require write authority.
            if (LocalFolderReadPolicy.state(modsDir) == LocalFolderState.READABLE)
                return scanInventoryForReview(emptySet()).mods
            if (LocalFolderReadPolicy.state(modsDir) == LocalFolderState.MISSING &&
                !bulkTransactions.hasPendingRecovery() && !profileTransactions.hasPendingRecovery() &&
                !safety.hasPendingRecovery()) return emptyList()
            throw failure
        }
        return if (backend is PrivilegedArchiveBackend) {
            scanInventoryForReview(emptySet(), backend).mods
        } else listInstalledMods()
    }

    @Synchronized fun previewRemoval(folder: String, uniqueId: String): RemovalReview {
        check(recoverArchiveBatch()) { "Mod transaction recovery requires manual inspection" }
        check(!bulkTransactions.hasPendingRecovery() && !profileTransactions.hasPendingRecovery() &&
            !safety.hasPendingRecovery()) { "Resolve pending mod operations before removal" }
        val backend = archiveBackend()
        val transaction = ModBatchTransaction(context.filesDir, modsDir, backend)
        val binding = transaction.storageBinding()
        val digest = transaction.destinationFingerprint(listOf(folder))
        val matches = scanInventoryForReview(setOf(uniqueId.lowercase(Locale.ROOT)),
            backend as? PrivilegedArchiveBackend).mods.filter { it.manifest.uniqueID.equals(uniqueId, true) }
        val mod = matches.singleOrNull()?.takeIf { it.folderName == folder }
            ?: error("Mod identity or folder is ambiguous; refresh the library")
        check(transaction.storageBinding() == binding && transaction.destinationFingerprint(listOf(folder)) == digest) {
            "Mod changed during review"
        }
        return RemovalReview(folder, mod.manifest.uniqueID, mod.manifest.version, backend.id, binding, digest)
    }

    @Synchronized fun removeReviewed(review: RemovalReview, stopped: Boolean): Boolean {
        check(stopped) { "Close Cinderbox and Stardew Valley before removal" }
        check(previewRemoval(review.folder, review.uniqueId) == review) { "Mod or storage changed; review removal again" }
        val backend = archiveBackend(review.provider)
        val transaction = ModBatchTransaction(context.filesDir, modsDir, backend)
        check(transaction.remove(review.folder, { source -> safety.snapshot(source) },
            review.existingDigest, review.storageBinding) == 1)
        publishInventoryChange()
        return true
    }

    /** Remove one validated mod folder, never an arbitrary path. */
    @Synchronized fun removeMod(folderName: String): Boolean {
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(profileTransactions.recover()) { "Profile recovery needs manual review" }
        val folder = safeFolder(folderName)
        check(!folder.exists() || File(folder, "manifest.json").isFile) { "Not a mod folder" }
        check(safety.recover()) { "An interrupted mod transaction needs recovery" }
        if (!folder.exists()) return false
        check(scanInventory(withSize = false).any { it.folderName == folderName }) { "Not a mod folder" }
        val snapshot = requireNotNull(safety.snapshot(folder)) { "Cannot snapshot mod before removal" }
        val held = File(modsDir, ".m5-delete-${UUID.randomUUID()}")
        safety.begin(folderName, snapshot, "remove")
        try {
            check(folder.renameTo(held)) { "Cannot stage mod removal" }
            check(held.deleteRecursively()) { "Could not finish mod removal" }
            safety.complete()
            publishInventoryChange()
            AppLogger.i(TAG, "Removed $folderName; retained snapshot ${snapshot.id}")
            return true
        } catch (failure: Exception) {
            if (!folder.exists() && held.exists()) held.renameTo(folder)
            throw failure
        }
    }

    /**
     * Install a mod from a zip file.
     * Handles single-mod, nested-folder, and multi-mod archives.
     */
    /** Legacy callers are fail-closed: installation always requires a matching review key. */
    @Deprecated("Use previewFromZip then approved install")
    fun installFromZip(zipFile: File): InstallResult = InstallResult.Error("Preview and confirm the archive in Mods first")

    /** A multi-mod archive is one durable transaction, never a partially installed subset. */
    @Synchronized fun installFromZip(zipFile: File, approvedReviewKey: String,
                                       mode: ModReplacementMode = ModReplacementMode.CLEAN_REPLACE,
                                       category: String = "",
                                       replacementOverrides: Map<String, ModReplacementMode> = emptyMap(),
                                       approvedProvider: String? = null, stopped: Boolean = false): InstallResult {
        val tempDir = Files.createTempDirectory(context.cacheDir.toPath(), "m9_extract_").toFile()
        try {
            // The approval includes ZIP bytes, all target actions AND original folder bytes.
            val plan = prepareArchivePlan(zipFile, tempDir, mode, category, replacementOverrides, approvedProvider)
            val currentReview = plan.preview
            check(currentReview.approvalKey == approvedReviewKey) {
                "Mod archive or installed files changed since review; review again"
            }
            // Commit exactly the sources and destinations resolved in the fresh plan.
            val entries = plan.entries
            check(entries.map { it.targetName } == currentReview.changes.map { it.folder }) {
                "Archive destinations changed since review"
            }
            check(plan.backend.id == "DIRECT" || stopped) { "Confirm that Cinderbox and Stardew Valley are fully closed before privileged archive installation" }
            val count = plan.transaction.install(entries, snapshot = { target ->
                safety.snapshot(target) // Verified against the physical plan before publication.
            }, expectedExistingDigest = currentReview.existingDigest,
                expectedStorageBinding = currentReview.storageBinding)
            // The transaction has committed: even an unreadable postimage must invalidate display state.
            val installed = try {
                check(count == entries.size) { "Incomplete mod batch installation" }
                val remote = plan.backend as? PrivilegedArchiveBackend
                if (remote == null) entries.mapNotNull { parseMod(safeFolder(it.targetName)) }
                else {
                    // The worker verified the complete physical postimage before acknowledging commit.
                    currentReview.manifests.zip(currentReview.changes).map { (manifest, change) ->
                        InstalledMod(manifest, change.folder, File(modsDir, change.folder).absolutePath,
                            !ModTreePaths.disabled(change.folder) && !change.folder.endsWith(DISABLED_SUFFIX))
                    }
                }
            } catch (failure: Exception) {
                publishInventoryChange()
                throw failure
            }
            publishInventoryChange(installed.takeIf { it.size == entries.size })
            AppLogger.i(TAG, "Installed mod archive as an atomic batch ($count mods)")
            return InstallResult.Success(installed)
        } catch (e: Exception) {
            AppLogger.e(TAG, "Atomic mod archive installation rejected", e)
            return InstallResult.Error(e.message ?: "Batch installation failed")
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun extractZip(zipFile: File, destDir: File): String {
        require(zipFile.isFile && zipFile.length() in 1..1_073_741_824L) { "Invalid mod archive size" }
        val hash = MessageDigest.getInstance("SHA-256")
        val raw = DigestInputStream(zipFile.inputStream(), hash).buffered()
        // 3,000 files, 128 MiB per entry, 1 GiB total uncompressed.
        val budget = ZipBudget(3_000, 128L * 1024 * 1024, 1024L * 1024 * 1024)
        val seen = mutableSetOf<String>()
        ZipInputStream(raw).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                budget.nextEntry()
                val path = entry.name.removeSuffix("/")
                require(path.isNotEmpty() && path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && 92.toChar() !in it && ':' !in it && it.none { char -> char.isISOControl() } }) { "Unsafe ZIP member" }
                require(seen.add(path.lowercase(Locale.ROOT))) { "Repeated or case-ambiguous ZIP member" }
                val file = File(destDir, entry.name)
                if (!file.canonicalPath.startsWith(destDir.canonicalPath + File.separator)) {
                    throw SecurityException("Zip entry outside target dir: ${entry.name}")
                }
                if (entry.isDirectory) {
                    file.mkdirs()
                } else {
                    file.parentFile?.mkdirs()
                    file.outputStream().buffered().use { out ->
                        budget.copyEntry(zip, out)
                    }
                }
                zip.closeEntry()
                entry = zip.nextEntry
            }
            // ZipInputStream stops at the central directory. Hash every remaining raw
            // byte too, including the ZIP comment, without opening the archive again.
            val buffer = ByteArray(64 * 1024)
            while (raw.read(buffer) >= 0) { /* digest stream consumes remaining bytes */ }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }
}
