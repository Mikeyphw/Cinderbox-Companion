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
import kotlinx.coroutines.flow.asSharedFlow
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

    private val displayManifestCache = LocalManifestCache()
    private val inventoryWork = InventoryWorkCounters()
    internal fun inventoryWorkSnapshot() = inventoryWork.snapshot()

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

    /**
     * Download admission is not install authorization. Check the same archive provider
     * that will prepare the review, without recovery or a live Mods mutation. Direct
     * access still receives the existing actual write probe; privileged access is
     * bounded by the fixed-root worker's review identity and provider authorization.
     */
    @Synchronized internal fun requireDownloadStorage() {
        val backend = archiveBackend()
        if (backend.id == "DIRECT") com.sdvsync.local.StoragePreflight.requireWritable(modsDir)
        // Privileged archiveBackend already verifies the fixed-root review identity.
    }

    private fun recoverArchiveBatch(): Boolean = runCatching {
        val provider = batchTransactions.pendingProvider() ?: return@runCatching true
        if (provider == "DIRECT") batchTransactions.recover()
        else ModBatchTransaction(context.filesDir, modsDir, archiveBackend(provider)).recover()
    }.getOrDefault(false)

    /** Display-cache notification only. Never used as an installation approval. */
    data class InventoryChange(val revision: Long, val installed: List<InstalledMod>? = null, val complete: Boolean = false)
    private val _inventoryChanges = MutableStateFlow(InventoryChange(0))
    val inventoryChanges = _inventoryChanges.asStateFlow()

    data class DisplaySnapshot(val revision: Long, val mods: List<InstalledMod>, val categories: Set<String> =
        InventoryIndexPolicy.parentCategories(mods.map { it.folderName })) {
        internal val profileMods by lazy { mods.filter { AdvancedLoadoutPolicy.validId(AdvancedLoadoutPolicy.key(it.manifest.uniqueID)) } }
        internal val requiredGraph by lazy { RequiredDependencyGraph(mods) }
        internal val profileGraph by lazy { if (profileMods.size == mods.size) requiredGraph else RequiredDependencyGraph(profileMods) }
    }
    @Volatile private var displaySnapshot: DisplaySnapshot? = null
    @Volatile private var displayBinding: InventoryBinding? = null
    private val inventoryIndex by lazy { LocalInventoryIndex(context) }
    private var indexImage: InventoryImage? = null
    private var indexDurable = false
    private var forceIndexRewrite = false
    @Volatile private var lastInventoryScan = 0L
    @Volatile private var lastInventoryCoverage = 0L
    private var auditAfter: String? = null
    private var auditBinding: InventoryBinding? = null
    private val inventoryDirty = java.util.concurrent.atomic.AtomicBoolean(true)
    private val inventoryEventGeneration = java.util.concurrent.atomic.AtomicLong()
    private val _inventoryInvalidations = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val inventoryInvalidations = _inventoryInvalidations.asSharedFlow()
    private val dirtyInventoryPaths = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val recentInventoryMutations = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val inventoryWatcher = LocalInventoryWatcher { path ->
        val generation = inventoryEventGeneration.incrementAndGet()
        val affected = if (dirtyInventoryPaths.size >= 4096) "" else path
        dirtyInventoryPaths[affected] = generation
        inventoryDirty.set(true)
        // A late observer notification from an exact app-owned folder move is
        // reconciled on the next foreground pass, not by an immediate extra scan.
        val recent = recentInventoryMutations[path] ?: 0L
        if (recent < android.os.SystemClock.elapsedRealtime()) _inventoryInvalidations.tryEmit(Unit)
    }

    private fun updateInventoryWatches() {
        val snapshot = displaySnapshot
        if (displayBinding?.provider == "DIRECT" && snapshot != null)
            inventoryWatcher.update(modsDir, snapshot.mods.map { it.folderName }, snapshot.categories)
        else inventoryWatcher.clear()
    }

    private fun providerPreference(): String =
        if (privilegedOrganizationAllowed()) com.sdvsync.fileaccess.FileAccessDetector(context)
            .getPreferredStrategy()?.uppercase(Locale.ROOT).orEmpty() else ""

    private fun bindingFor(backend: BatchPhysicalBackend): InventoryBinding? = runCatching {
        val root = backend.rootIdentity()
        require(root.key.isNotBlank() && root.key != "ABSENT")
        InventoryBinding(installation.id, root.canonicalPath, root.key, backend.id, providerPreference())
    }.getOrNull()

    private fun readIndex(binding: InventoryBinding): InventoryImage? {
        indexImage?.takeIf { it.binding == binding }?.let { return it }
        return runCatching { inventoryIndex.read(binding, parser) }.onFailure {
            AppLogger.e(TAG, "Local inventory cache unreadable; rebuilding", it)
        }.getOrNull().also { indexImage = it; indexDurable = it != null }
    }

    private fun persistIndex(binding: InventoryBinding, rows: List<InventoryRecord>,
                             renames: Map<String, String> = emptyMap(), categories: Set<String>? = null): InventoryImage {
        val previous = readIndex(binding)
        val image = InventoryIndexPolicy.reconcile(previous, binding, rows, renames, categories)
        val durable = if (indexDurable) previous else runCatching { inventoryIndex.read(binding, parser) }.getOrNull()
        val result = runCatching {
            // An explicitly requested rebuild may discard a malformed cache scope.
            // Ordinary reads never delete a competing writer's generation.
            if (forceIndexRewrite && durable == null) inventoryIndex.forget(binding)
            inventoryIndex.write(durable, image, rewrite = forceIndexRewrite || !indexDurable)
        }.onFailure { AppLogger.e(TAG, "Local inventory cache write failed; metadata will reconcile", it) }.getOrNull()
        indexDurable = result != null
        if (indexDurable) forceIndexRewrite = false
        val updated = image.copy(generation = result?.generation ?: image.generation)
        indexImage = updated
        return updated
    }

    /** Only confirmed in-process display state can inform the scoped toggle path.
     * Persisted startup rows are returned separately and never promote themselves. */
    fun cachedDisplayInventory(): DisplaySnapshot? = displaySnapshot?.takeIf {
        it.revision == _inventoryChanges.value.revision &&
            (displayBinding == null || displayBinding?.preference == providerPreference())
    }

    /** Background read of the cache scope, with fresh root/provider identity.
     * This does not publish an InventoryChange, seed a profile or authorize a write. */
    data class WarmInventory(val scope: String, val mods: List<InstalledMod>, val categories: Set<String>)

    @Synchronized fun warmDisplayInventory(): WarmInventory? {
        val backend = runCatching { archiveBackend() }.getOrNull()
            ?: DirectBatchPhysicalBackend(modsDir).takeIf { LocalFolderReadPolicy.state(modsDir) == LocalFolderState.READABLE }
        val binding = backend?.let(::bindingFor)
        if (displayBinding != binding) {
            displaySnapshot = null
            displayBinding = null
            inventoryDirty.set(true)
            inventoryWatcher.clear()
            dirtyInventoryPaths.clear()
            recentInventoryMutations.clear()
        }
        if (binding == null) return null
        cachedDisplayInventory()?.let { return WarmInventory(binding.key,it.mods,it.categories) }
        return readIndex(binding)?.let { WarmInventory(binding.key,it.mods,it.categories) }
    }

    fun verifiedInventoryScope(): String? = displayBinding?.key

    @Synchronized internal fun closeFixtureInventory() {
        check(modsDir.canonicalFile.toPath().startsWith(context.cacheDir.canonicalFile.toPath()))
        inventoryWatcher.clear()
        inventoryIndex.close()
    }

    @Synchronized internal fun workspaceDeploymentScope(): String? =
        runCatching { bindingFor(archiveBackend())?.key }.getOrNull()

    @Synchronized internal fun observeWorkspaceDeploymentInventory(scope: String): List<InstalledMod> {
        check(bindingFor(archiveBackend())?.key == scope) { "Original Mods scope unavailable" }
        val current = observeProfileInventory()
        check(bindingFor(archiveBackend())?.key == scope) { "Mods scope changed during recovery" }
        return current
    }
    fun hasInventoryInvalidation(): Boolean = dirtyInventoryPaths.isNotEmpty()

    fun needsInventoryReconciliation(): Boolean = inventoryDirty.get() || displaySnapshot == null ||
        displayBinding?.preference != providerPreference() ||
        InventoryReconcilePolicy.coverageDue(android.os.SystemClock.elapsedRealtime(), lastInventoryCoverage)

    @Synchronized fun invalidateDisplayInventory() = publishInventoryChange()

    /** Explicit maintenance: full manifest verification and rewrite of this cache scope only. */
    @Synchronized fun requestInventoryIndexRebuild() {
        forceIndexRewrite = true
        inventoryDirty.set(true)
    }

    private fun publishInventoryChange(installed: List<InstalledMod>? = null, complete: Boolean = false,
                                       removed: Set<String> = emptySet(), renames: Map<String, String> = emptyMap(),
                                       provider: String? = null, observed: InventoryImage? = null, categoryPostimage: Set<String>? = null) {
        val previous = _inventoryChanges.value
        val revision = previous.revision + 1
        val cached = displaySnapshot?.takeIf { it.revision == previous.revision }
        val binding = observed?.binding ?: displayBinding?.takeIf { old ->
            provider != null && provider == old.provider &&
                runCatching { bindingFor(archiveBackend(provider)) == old }.getOrDefault(false)
        }
        val next = when {
            installed == null || displayBinding != null && binding == null -> null
            complete -> installed.toList()
            cached != null -> {
                val folders = installed.map { it.folderName }.toSet() + removed + renames.keys
                (cached.mods.filterNot { it.folderName in folders } + installed)
                    .sortedBy { it.manifest.name.lowercase(Locale.ROOT) }
            }
            else -> null
        }
        val categories = if (next == null) emptySet() else InventoryIndexPolicy.validCategories(
            (categoryPostimage ?: observed?.categories ?: cached?.categories.orEmpty()) +
                InventoryIndexPolicy.parentCategories(next.map { it.folderName }), next.map { it.folderName }.toSet())
        val indexed = if (next != null && binding != null) runCatching {
            val old = indexImage?.takeIf { it.binding == binding }?.records.orEmpty().associateBy { it.mod.folderName }
            val reverse = renames.entries.associate { it.value to it.key }
            val touched = installed.orEmpty().map { it.folderName }.toSet()
            val observedByPath = observed?.records?.associateBy { it.mod.folderName }.orEmpty()
            val rows = next.map { mod ->
                observedByPath[mod.folderName] ?: InventoryRecord(mod,
                    if (mod.folderName in reverse) old[reverse[mod.folderName]]?.evidence
                    else if (mod.folderName !in touched || complete && old[mod.folderName]?.mod == mod) old[mod.folderName]?.evidence
                    else null)
            }
            persistIndex(binding, rows, renames, categories).mods
        }.onFailure { AppLogger.e(TAG, "Inventory index delta refused; using observed display", it) }.getOrNull() else null

        // Unknown outcome or changed binding must invalidate the previous durable scope.
        if (next == null || binding == null && displayBinding != null) {
            (displayBinding ?: indexImage?.binding)?.let { old -> runCatching { inventoryIndex.forget(old) } }
            indexImage = null; indexDurable = false
            inventoryDirty.set(true)
        }
        displaySnapshot = next?.let { DisplaySnapshot(revision, indexed ?: it, categories) }
        displayBinding = binding.takeIf { next != null }
        if (next != null && binding != null) {
            val affected = installed.orEmpty().map { it.folderName }.toSet() + removed + renames.keys
            val now = android.os.SystemClock.elapsedRealtime()
            recentInventoryMutations.entries.removeIf { it.value < now }
            // A complete profile postimage contains unchanged rows as well. Only
            // the explicit moved/removed paths are known controlled changes.
            val controlled = if (complete) removed + renames.keys + renames.values else affected
            controlled.forEach { path -> recentInventoryMutations[path] = now + 750 }
            dirtyInventoryPaths.entries.forEach { entry ->
                if (controlled.any { entry.key == it || entry.key.startsWith("$it/") })
                    dirtyInventoryPaths.remove(entry.key,entry.value)
            }
            inventoryDirty.set(dirtyInventoryPaths.isNotEmpty())
        }
        updateInventoryWatches()
        // Send a complete confirmed postimage for removals/renames as well as full refreshes.
        val full = complete || removed.isNotEmpty() || renames.isNotEmpty()
        val delta = if (next == null || full) displaySnapshot?.mods else installed?.let { rows ->
            val ids = rows.map { it.folderName }.toSet()
            displaySnapshot?.mods?.filter { it.folderName in ids } ?: rows
        }
        _inventoryChanges.value = InventoryChange(revision, delta, full && next != null)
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
        check(BuildConfig.CBNX_LAB || modsDir.canonicalFile.toPath().startsWith(context.cacheDir.canonicalFile.toPath())) {
            "Review the retained snapshot before restoring"
        }
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(recoverProfileTransactions()) { "Profile recovery needs manual review" }
        check(safety.recover()) { "An interrupted mod operation needs recovery" }
        val snapshot = safety.list().firstOrNull { it.id == id } ?: return false
        val manifest = requireNotNull(safety.snapshotManifest(id)?.let { parser.parse(it.readText()) }) { "Invalid snapshot manifest" }
        val inventory = scanInventory()
        check(inventory.none { it.manifest.uniqueID.equals(manifest.uniqueID, true) && it.folderName != snapshot.folder }) { "Snapshot would duplicate an installed UniqueID at another location" }
        check(inventory.none { it.folderName == snapshot.folder && !it.manifest.uniqueID.equals(manifest.uniqueID, true) }) { "Snapshot target belongs to another mod" }
        val target = safeFolder(snapshot.folder)
        check(!target.exists() || inventory.any { it.folderName == snapshot.folder }) { "Snapshot target is not a mod" }
        return safety.restore(id).also { if (it) publishInventoryChange(
            runCatching { parseMod(target, withSize = false) }.getOrNull()?.let(::listOf), provider = "DIRECT") }
    }

    /** A read-only review of all destination changes. ZIP extraction uses existing budgets. */
    @Synchronized fun previewFromZip(zipFile: File, mode: ModReplacementMode = ModReplacementMode.CLEAN_REPLACE,
                                      category: String = "",
                                      replacementOverrides: Map<String, ModReplacementMode> = emptyMap(),
                                      checkImportDependencies: Boolean = false): ModArchivePreview {
        val temporary = Files.createTempDirectory(context.cacheDir.toPath(), "mod_preview_").toFile()
        try {
            return prepareArchivePlan(zipFile, temporary, mode, category, replacementOverrides, checkImportDependencies = checkImportDependencies).preview
        } finally { temporary.deleteRecursively() }
    }

    private data class ArchivePlan(val preview: ModArchivePreview, val entries: List<BatchModEntry>,
                                   val backend: BatchPhysicalBackend, val transaction: ModBatchTransaction,
                                   val inventory: List<InstalledMod>, val invalidIds: Set<String>)

    /** One extraction and one identity lookup per review or commit, with the same staged sources. */
    private fun prepareArchivePlan(zipFile: File, temporary: File, mode: ModReplacementMode,
                                   category: String, replacementOverrides: Map<String, ModReplacementMode>,
                                   requiredProvider: String? = null, checkImportDependencies: Boolean = false): ArchivePlan {
        val overrides = replacementOverrides.toSortedMap()
        require(overrides.size <= 128 && overrides.keys.all {
            it.isNotBlank() && it == it.lowercase(Locale.ROOT) && it.toByteArray(Charsets.UTF_8).size <= 256 &&
                it.none { char -> char.isISOControl() }
        }) { "Invalid per-manifest replacement choices" }
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(recoverProfileTransactions()) { "Profile recovery needs manual review" }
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
        val byIdentity = currentMods.groupBy { it.manifest.uniqueID.lowercase(Locale.ROOT) }
        val destinationCategory = remote?.category(category) ?: ModTreePaths.category(modsDir, category)
        val changes = incomingManifests.map { (manifestFile, manifest) ->
            val source = requireNotNull(manifestFile.parentFile)
            val name = source.name.takeIf { it != temporary.name }
                ?: manifest.name.replace(Regex("[^a-zA-Z0-9._\\- ]"), "")
            val matches = byIdentity[manifest.uniqueID.lowercase(Locale.ROOT)].orEmpty()
            require(matches.size <= 1) { "Duplicate installed mod ID: ${manifest.uniqueID}" }
            val newName = if (destinationCategory.isEmpty()) name else "$destinationCategory/$name"
            val relative = matches.singleOrNull()?.folderName ?: if (ProfileInstallPreference.autoEnable(context)) newName else ModTreePaths.toggle(newName, false)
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
        val incoming = incomingManifests.map { it.second }
        val dependencyBlock = if (checkImportDependencies) ImportDependencyPolicy.block(
            currentMods, incoming, changes, inventory.invalidIds) else null
        val preview = ModArchivePreview(digest, changes,
            transaction.destinationFingerprint(changes.map { it.folder }), mode, destinationCategory, overrides,
            incoming, inventory.warning, storageBinding, backend.id, dependencyBlock)
        check(transaction.storageBinding() == storageBinding) { "Archive storage changed while reviewing" }
        val entries = changes.zip(sourceFolders).map { (change, source) ->
            BatchModEntry(change.folder, source, overrides[change.uniqueId.lowercase(Locale.ROOT)] ?: mode)
        }
        return ArchivePlan(preview, entries, backend, transaction, currentMods, inventory.invalidIds)
    }

    /**
     * Scan the Mods/ directory and parse all installed mods.
     */
    @Synchronized fun listInstalledMods(): List<InstalledMod> {
        // Do not recover or migrate anything until the actual Mods root is readable.
        when (LocalFolderReadPolicy.state(modsDir)) {
            LocalFolderState.MISSING -> {
                check(!bulkTransactions.hasPendingRecovery() &&
                    !batchTransactions.hasPendingRecovery() && !profileTransactions.hasPendingRecovery() && !profileFolderJournal.hasPendingRecovery() &&
                    !safety.hasPendingRecovery()) { "Mods folder missing with pending recovery. Review existing transactions." }
                return emptyList()
            }
            LocalFolderState.READABLE -> Unit
            else -> error("Cannot read the Cinderbox Mods directory. Check direct file access.")
        }
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(recoverProfileTransactions()) { "Profile recovery needs manual review" }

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

    @Synchronized fun observeInstalledModsForUpdate(): List<InstalledMod> =
        scanInventoryForReview(emptySet(), archiveBackend() as? PrivilegedArchiveBackend).mods

    @Synchronized fun observeUpdateStorageBinding(): String =
        ModBatchTransaction(context.filesDir, modsDir, archiveBackend()).storageBinding()

    @Synchronized fun observeUpdateInventorySnapshot(): Pair<List<InstalledMod>, String> {
        val binding = observeUpdateStorageBinding()
        val mods = observeInstalledModsForUpdate()
        check(observeUpdateStorageBinding() == binding) { "Mods storage changed; refresh the update plan" }
        return mods to binding
    }

    /** Version context is advisory, sourced from the actual last local runtime log. */
    fun offlineBatchMetadata(manifest: com.sdvsync.mods.models.ModManifest) = OfflineBatchCatalog(context).read(manifest)

    fun updateRuntimeContext(): com.sdvsync.mods.api.SmapiUpdateContext {
        val candidates = listOf("SMAPI-latest.txt", "SMAPI-crash.txt")
        val report = candidates.asSequence().mapNotNull { name ->
            runCatching {
                val log = File(File(modsDir.parentFile, "ErrorLogs"), name)
                if (!log.isFile || !com.sdvsync.local.PlatformStoragePaths.inspect(log).safe) null
                else log.inputStream().buffered().use { input ->
                    // Runtime headers are at startup. Do not require a huge gameplay log
                    // to fit the diagnostics import limit, or decode a truncated multibyte line.
                    val prefix = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (prefix.size() < 256 * 1024) {
                        val n = input.read(buffer, 0, minOf(buffer.size, 256 * 1024 - prefix.size()))
                        if (n < 0) break
                        prefix.write(buffer, 0, n)
                    }
                    val header = prefix.toString("UTF-8").lineSequence().firstOrNull {
                        Regex("\\bSMAPI\\s+[0-9].*?with Stardew Valley\\s+[0-9]", RegexOption.IGNORE_CASE).containsMatchIn(it)
                    } ?: return@use null
                    ModHealth.analyzeLog(header.byteInputStream())
                }
            }.getOrNull()?.takeIf { !it.conflictingVersions && it.apiVersion != null && it.gameVersion != null }
        }.firstOrNull()
        return com.sdvsync.mods.api.SmapiUpdateContext(report?.apiVersion, report?.gameVersion)
    }

    private fun scanInventory(withSize: Boolean = true): List<InstalledMod> {
        inventoryWork.catalogStart()
        LocalLibraryTrace.counters(inventoryWork.snapshot())
        return ModTreePaths.manifests(modsDir).map { folder ->
            requireNotNull(parseMod(folder, withSize)) { "Unreadable or invalid installed manifest: ${ModTreePaths.relative(modsDir, folder)}/manifest.json" }
        }.sortedBy { it.manifest.name.lowercase(Locale.ROOT) }
    }

    private data class ReviewInventory(val mods: List<InstalledMod>, val warning: String?, val categories: Set<String> = emptySet(), val invalidIds: Set<String> = emptySet())

    /** Keep the strict bulk/profile inventory separate from destination-scoped installation. */
    private fun scanInventoryForReview(incomingIds: Set<String>, remote: PrivilegedArchiveBackend? = null, rejectInvalidKnownIdentity: Boolean = false, displayCache: Boolean = false): ReviewInventory {
        inventoryWork.strictStart()
        LocalLibraryTrace.counters(inventoryWork.snapshot())
        val mods = mutableListOf<InstalledMod>()
        val problems = mutableListOf<String>()
        val invalidIds = mutableSetOf<String>()
        val display = if (displayCache) remote?.displayInventory() else null
        val rows = display?.first ?: remote?.reviewManifests() ?: ModTreePaths.reviewManifests(modsDir).map { candidate ->
            ArchiveWire.ManifestRow(candidate.file.relativeTo(modsDir).invariantSeparatorsPath,
                candidate.validLayout, candidate.file.readText(), ModConfigBytes.present(candidate.file.parentFile!!))
        }
        inventoryWork.strictRows(rows.size)
        for (candidate in rows) {
            val relative = candidate.path
            val text = candidate.text
            val manifest = if (displayCache) displayManifestCache.parse(text, parser::parse) else parser.parse(text)
            val identity = manifest?.uniqueID ?: if (displayCache) null else parser.readUniqueId(text)
            if (!candidate.valid || manifest == null) {
                require(identity == null || identity.lowercase(Locale.ROOT) !in incomingIds) {
                    "Incoming mod identity conflicts with an invalid or misplaced installed manifest: $relative"
                }
                identity?.lowercase(Locale.ROOT)?.let(invalidIds::add)
                problems += relative
                continue
            }
            val path = relative.substringBeforeLast('/', "")
            require(ModTreePaths.valid(path))
            val folder = File(modsDir, path)
            mods += InstalledMod(manifest = manifest, folderName = path, folderPath = folder.absolutePath,
                enabled = !ModTreePaths.disabled(path) && !folder.name.endsWith(DISABLED_SUFFIX),
                installedAt = if (remote == null) File(modsDir, relative).lastModified() else 0L, fileSize = 0L, hasConfig = candidate.hasConfig)
        }
        if (rejectInvalidKnownIdentity) require(mods.none { it.manifest.uniqueID.lowercase(Locale.ROOT) in invalidIds }) {
            "An invalid manifest conflicts with an installed mod identity. Check Mod health."
        }
        val warning = problems.takeIf { it.isNotEmpty() }?.let {
            "${it.size} unrelated installed manifest(s) could not be used. They will not be changed. " +
                "Check Mod health: " + it.sorted().take(3).joinToString()
        }
        return ReviewInventory(mods, warning, display?.second.orEmpty(), invalidIds)
    }

    /** Queue ordering and exact update identity need manifests, not asset validation. */
    @Synchronized fun observeInstalledModsForInstallReview(incomingIds: Set<String>, provider: String? = null): List<InstalledMod> =
        scanInventoryForReview(incomingIds.map { it.lowercase(Locale.ROOT) }.toSet(),
            archiveBackend(provider) as? PrivilegedArchiveBackend).mods

    private fun parseMod(folder: File, withSize: Boolean = true): InstalledMod? {
        val manifestFile = File(folder, "manifest.json")
        if (!manifestFile.exists()) return null
        inventoryWork.folderRead()
        val manifest = parser.parse(manifestFile.readText()) ?: return null
        val relative = ModTreePaths.relative(modsDir, folder)
        val enabled = !ModTreePaths.disabled(relative) && !folder.name.endsWith(DISABLED_SUFFIX)
        return InstalledMod(manifest = manifest, folderName = relative, folderPath = folder.absolutePath,
            enabled = enabled, installedAt = manifestFile.lastModified(),
            fileSize = if (withSize) folder.walk().filter { it.isFile }.sumOf { it.length() } else 0L, hasConfig = ModConfigBytes.present(folder))
    }

    private val profileSwitches get() = ProfileSwitchStore(context.noBackupFilesDir, modsDir)
    private val profileConfigs get() = ProfileConfigVault(context.noBackupFilesDir, modsDir)
    private val profileFolderRoot get() = File(context.noBackupFilesDir, "profile-folder-transactions")
    private val profileFolderJournal get() = ModBulkTransaction(profileFolderRoot, modsDir)

    private fun profileFolderEngine(provider: String): Pair<ModBulkTransaction, FolderTransactionBackend?> {
        val backend = if (provider == "DIRECT") null else {
            check(privilegedOrganizationAllowed())
            PrivilegedFolderBackend.create(context, provider)
        }
        return ModBulkTransaction(profileFolderRoot, modsDir, backend) to backend
    }

    private fun recoverProfileTransactions(): Boolean = runCatching {
        check(profileTransactions.recover())
        val provider = profileFolderJournal.pendingProvider() ?: return@runCatching !profileFolderJournal.hasPendingRecovery()
        profileFolderEngine(provider).first.recoverOrganization()
    }.getOrDefault(false)

    private fun profileInventoryReview(provider: String, selectedIds: Set<String> = emptySet()): ReviewInventory {
        val observed = scanInventoryForReview(selectedIds, archiveBackend(provider) as? PrivilegedArchiveBackend)
        // Profile membership is by ID, including all valid copies. Invalid
        // manifests/IDs stay untouched and are reported as advisory findings.
        require(ModTreePaths.disjoint(observed.mods.map { it.folderName })) { "Unsafe or overlapping mod inventory" }
        val (valid, invalid) = observed.mods.partition { AdvancedLoadoutPolicy.validId(AdvancedLoadoutPolicy.key(it.manifest.uniqueID)) }
        return ReviewInventory(valid, listOfNotNull(observed.warning,
            invalid.takeIf { it.isNotEmpty() }?.let { "${it.size} mod(s) have invalid profile IDs and will not be changed." })
            .joinToString(" ").ifBlank { null })
    }

    private fun profileInventory(provider: String): List<InstalledMod> = profileInventoryReview(provider).mods

    @Synchronized fun observeProfileInventory(): List<InstalledMod> {
        recoverBeforeOrganization()
        return profileInventory(archiveBackend().id)
    }

    @Synchronized fun previousLoadout(): ProfileSwitchReceipt? = profileSwitches.read()

    private fun physicalProfileReview(plan: LoadoutPlan, provider: String, undo: Boolean,
                                      current: List<InstalledMod>): BulkFolderReview? {
        if (!plan.canSwitch || plan.preview.steps.isEmpty()) return null
        val engine = profileFolderEngine(provider).first
        val moves = plan.preview.steps.map { ProfileFolderMove(it.fromFolder, it.toFolder) }
        val physical = if (undo) engine.reviewUndo(plan.preview.fingerprint)
            else engine.review(moves, plan.preview.fingerprint, if (plan.membershipChanges != null) BulkMoveKind.PROFILE_MEMBERSHIP else BulkMoveKind.PROFILE_TOGGLE)
        check(physical.moves.toSet() == moves.toSet() &&
            physical.kind in setOf(BulkMoveKind.TOGGLE, BulkMoveKind.PROFILE_TOGGLE, BulkMoveKind.PROFILE_MEMBERSHIP)) {
            "Previous profile operation does not match the reviewed inverse"
        }
        if (physical.kind.profileRename) {
            inventoryWork.scopedWitness(physical.moves.size)
            LocalLibraryTrace.counters(inventoryWork.snapshot())
            val byFolder = current.associateBy { it.folderName }
            check(physical.manifestFingerprints == physical.moves.map { move ->
                ModCompatibility.fingerprint(listOf(requireNotNull(byFolder[move.from])))
            }) { "Selected mod manifest changed; refresh the library before retrying" }
        }
        return physical
    }

    /** Membership inverses restore exact old paths (including legacy suffixes), not
     * a newly computed dot rename or normalization of duplicate copies. */
    private fun membershipUndoPlan(profile: ModProfile, current: List<InstalledMod>,
                                   provider: String, receipt: ProfileSwitchReceipt): LoadoutPlan {
        val inverse = profileFolderEngine(provider).first.reviewUndo(ModCompatibility.fingerprint(current))
        check(inverse.kind == BulkMoveKind.PROFILE_MEMBERSHIP)
        val byFolder = current.associateBy { it.folderName }
        val steps = inverse.moves.map { move ->
            val mod = requireNotNull(byFolder[move.from])
            ModProfileStep(mod.manifest.uniqueID, mod.manifest.name, move.from, move.to, !mod.enabled)
        }
        val preview = ModProfilePreview(ModCompatibility.fingerprint(current), steps, emptyList())
        check(AdvancedLoadoutPolicy.afterFingerprint(current, preview) == receipt.before) { "Previous folder image changed" }
        return LoadoutPlan(profile, profile.copy(enabledModIds = receipt.oldIds), emptySet(), emptySet(),
            emptySet(), emptySet(), emptyList(), preview)
    }

    /** Fresh complete inventory and physical byte witness. No mutation until confirm. */
    @Synchronized fun previewLoadout(profile: ModProfile, includeRequired: Boolean, omitMissing: Boolean,
                                     undo: ProfileSwitchReceipt? = null): LoadoutPlan {
        recoverBeforeOrganization()
        val provider = if (undo == null) archiveBackend().id else
            requireNotNull(profileFolderJournal.undoProvider()) { "No provider-bound previous switch; review a new switch" }
        val observed = profileInventoryReview(provider)
        val current = observed.mods
        if (undo != null) check(profileSwitches.read() == undo && undo.status(current) == "UNDO_AVAILABLE")
        val proposed = if (undo != null && profileFolderEngine(provider).first.undoKind() == BulkMoveKind.PROFILE_MEMBERSHIP)
            membershipUndoPlan(profile, current, provider, undo)
        else AdvancedLoadoutPolicy.plan(profile, current, includeRequired, omitMissing)
        val plan = proposed.copy(issues = proposed.issues + listOfNotNull(observed.warning))
        val physical = physicalProfileReview(plan, provider, undo != null, current)
        return plan.copy(provider = provider, filesystemWitness = physical?.let(::physicalWitness))
    }

    private fun verifyMembershipGuards(plan: LoadoutPlan, current: List<InstalledMod>, provider: String) {
        if (plan.membershipGuardIds.isEmpty()) return
        val byId = current.groupBy { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }
        val guards = plan.membershipGuardIds.sorted().map { id ->
            requireNotNull(byId[id]?.singleOrNull()).also { check(it.enabled) }
        }
        inventoryWork.prerequisiteWitness(guards.size)
        val actual = profileFolderEngine(provider).first.manifestFingerprints(guards.map { it.folderName })
        check(actual == guards.map { ModCompatibility.fingerprint(listOf(it)) }) {
            "A required enabled mod changed; refresh the inventory and retry"
        }
    }

    /** Catalog rows choose the paths only; every changed manifest and rename is physically
     * verified by the selected provider. Explicit refresh discovers external additions. */
    @Synchronized fun previewMembership(source: ModProfile, ids: Set<String>, enabled: Boolean,
                                      requests: Map<String, Boolean> = ids.associateWith { enabled }): Pair<LoadoutPlan, List<InstalledMod>> {
        recoverBeforeOrganization()
        val backend = archiveBackend()
        val provider = backend.id
        val cached = cachedDisplayInventory()
        val snapshot = cached?.takeIf {
            displayBinding != null && bindingFor(backend) == displayBinding
        }
        check(displaySnapshot == null || snapshot != null) { "Mods storage identity changed; refresh inventory before retrying" }
        val current = snapshot?.mods?.filter { AdvancedLoadoutPolicy.validId(AdvancedLoadoutPolicy.key(it.manifest.uniqueID)) }
            ?: profileInventoryReview(provider, ids).mods
        val result = (snapshot?.requiredGraph ?: RequiredDependencyGraph(current)).resolve(requests)
        val plan = RequiredDependencyGraph.plan(source, current, result.changes).copy(membershipErrors = result.errors, issues = result.warnings,
            membershipGuardIds = result.unchangedPrerequisites)
        verifyMembershipGuards(plan, current, provider)
        val physical = physicalProfileReview(plan, provider, false, current)
        return plan.copy(provider = provider, filesystemWitness = physical?.let(::physicalWitness),
            displayRevision = snapshot?.revision) to current
    }

    /** Durable profile deployment is pinned to the verified scope and cached generation. */
    @Synchronized internal fun previewWorkspaceDeployment(source: ModProfile, desired: Set<String>,
        scope: String): Pair<LoadoutPlan, List<InstalledMod>> {
        recoverBeforeOrganization()
        val backend = archiveBackend()
        val snapshot = requireNotNull(cachedDisplayInventory()) { "Refresh local inventory before deployment" }
        check(displayBinding?.key == scope && bindingFor(backend) == displayBinding) {
            "Mods storage changed; restore the original scope before retrying"
        }
        val current = snapshot.profileMods
        val result = WorkspaceDeploymentPolicy.difference(current, desired, snapshot.profileGraph)
        val plan = RequiredDependencyGraph.plan(source, current, result.changes).copy(
            membershipErrors = result.errors, issues = result.warnings, membershipGuardIds = result.unchangedPrerequisites,
            resolvedDesiredIds = desired + result.resolvedEnabled)
        verifyMembershipGuards(plan, current, backend.id)
        val physical = physicalProfileReview(plan, backend.id, false, current)
        return plan.copy(provider = backend.id, filesystemWitness = physical?.let(::physicalWitness),
            displayRevision = snapshot.revision) to current
    }

    private fun commitLoadout(plan: LoadoutPlan, stopped: Boolean, observation: GameSessionObservation,
                              undo: ProfileSwitchReceipt?, observed: List<InstalledMod>? = null,
                              observedRevision: Long? = null): Pair<Int, List<InstalledMod>> {
        check(ModOrganization.permitsReviewedWrite(stopped, observation)) { "Stop the game and explicitly acknowledge before switching" }
        recoverBeforeOrganization()
        val provider = requireNotNull(plan.provider) { "Review the provider and exact folder bytes first" }
        check(if (undo == null) archiveBackend().id == provider else profileFolderJournal.undoProvider() == provider) {
            "Profile storage provider changed"
        }
        val current = if (plan.displayRevision != null) {
            val cached = cachedDisplayInventory()
            check(cached?.revision == plan.displayRevision && displayBinding != null &&
                bindingFor(archiveBackend(provider)) == displayBinding) { "Local mod inventory changed; retry the toggle" }
            requireNotNull(cached).mods.filter { AdvancedLoadoutPolicy.validId(AdvancedLoadoutPolicy.key(it.manifest.uniqueID)) }
        } else if (observed != null && observedRevision != null) {
            check(observedRevision == inventoryChanges.value.revision) { "Local inventory changed; review again" }
            observed
        } else profileInventory(provider)
        if (undo != null) check(profileSwitches.read() == undo && undo.status(current) == "UNDO_AVAILABLE" &&
            AdvancedLoadoutPolicy.ids(plan.target) == undo.oldIds) { "Previous switch changed" }
        val fresh = if (undo != null && profileFolderEngine(provider).first.undoKind() == BulkMoveKind.PROFILE_MEMBERSHIP)
            membershipUndoPlan(plan.source, current, provider, undo)
        else plan.membershipChanges?.let { RequiredDependencyGraph.plan(plan.source, current, it) }
            ?: AdvancedLoadoutPolicy.plan(plan.target, current, false, false)
        check(plan.canSwitch && fresh.canSwitch && fresh.preview == plan.preview) { "Loadout or inventory changed; review again" }
        verifyMembershipGuards(plan, current, provider)
        if (fresh.preview.steps.isEmpty()) return 0 to current
        val physical = requireNotNull(physicalProfileReview(fresh, provider, undo != null, current))
        check(physicalWitness(physical) == plan.filesystemWitness) { "Reviewed folder contents changed" }
        val receipt = undo ?: profileSwitches.prepare(current, fresh)
        val count = try {
            profileFolderEngine(provider).first.applyOrganization(physical, fresh.preview.fingerprint)
        } catch (failure: Exception) {
            // A proven rollback does not invalidate a still-current display snapshot.
            if (failure !is BulkOperationRolledBackException) publishInventoryChange()
            throw failure
        }
        // The provider verified each destination identity and promoted the rollback journal.
        // The other rows were not touched. Derive the postimage without rewalking Mods.
        val postimage = AdvancedLoadoutPolicy.postimage(current, fresh.preview)
        if (receipt.status(postimage) != if (undo == null) "UNDO_AVAILABLE" else "ORIGINAL_LOADOUT") {
            publishInventoryChange()
            error("Switch postimage changed; inspect Mods")
        }
        // Profile inventory excludes invalid IDs; retain those display-only rows from the
        // previous full snapshot, if known, rather than losing them from the library.
        val extra = displaySnapshot?.mods?.filterNot { AdvancedLoadoutPolicy.validId(AdvancedLoadoutPolicy.key(it.manifest.uniqueID)) }.orEmpty()
        if (displaySnapshot != null) publishInventoryChange((postimage + extra).sortedBy { it.manifest.name.lowercase(Locale.ROOT) }, complete = true,
            renames = fresh.preview.steps.associate { it.fromFolder to it.toFolder }, provider = provider)
        else {
            // No complete display image exists (e.g. a detail-only caller). Do not hide invalid
            // rows by presenting a profile-only list as a complete library.
            publishInventoryChange()
        }
        return count to postimage
    }

    @Synchronized fun switchReviewedLoadout(plan: LoadoutPlan, stopped: Boolean, observation: GameSessionObservation): Int =
        commitLoadout(plan, stopped, observation, null).first

    @Synchronized fun switchReviewedLoadoutWithInventory(plan: LoadoutPlan, stopped: Boolean, observation: GameSessionObservation,
                                                        observed: List<InstalledMod>? = null,
                                                        observedRevision: Long? = null): Pair<Int, List<InstalledMod>> =
        commitLoadout(plan, stopped, observation, null, observed, observedRevision)

    @Synchronized fun undoReviewedLoadout(receipt: ProfileSwitchReceipt, plan: LoadoutPlan,
                                          stopped: Boolean, observation: GameSessionObservation): Int =
        commitLoadout(plan, stopped, observation, receipt).first

    @Synchronized fun profileConfigBackups(): List<ProfileConfigBackup> = profileConfigs.list()

    private fun readProfileConfig(backend: BatchPhysicalBackend, mod: InstalledMod): ByteArray? =
        if (backend is PrivilegedArchiveBackend) backend.readConfig(mod.folderName, mod.manifest.uniqueID, mod.manifest.version)
        else safeFolder(mod.folderName).let { folder ->
            val observed = requireNotNull(parseMod(folder, withSize = false))
            check(observed.manifest.uniqueID == mod.manifest.uniqueID && observed.manifest.version == mod.manifest.version)
            ModConfigBytes.read(folder)
        }

    @Synchronized fun captureProfileConfigs(profile: ModProfile): ProfileConfigBackup {
        recoverBeforeOrganization()
        val backend = archiveBackend()
        val root = backend.rootIdentity()
        val current = profileInventory(backend.id)
        return profileConfigs.captureWith(profile, current) { mod ->
            check(backend.rootIdentity() == root)
            val bytes = readProfileConfig(backend, mod)
            check(backend.rootIdentity() == root)
            bytes
        }
    }

    @Synchronized fun previewProfileConfig(snapshotId: String, uid: String): ProfileConfigReview {
        recoverBeforeOrganization()
        val backend = archiveBackend()
        val tx = ModBatchTransaction(context.filesDir, modsDir, backend)
        val binding = tx.storageBinding()
        val inventory = profileInventory(backend.id)
        val mod = inventory.single { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) == uid }
        val digest = tx.destinationFingerprint(listOf(mod.folderName))
        val review = profileConfigs.previewWith(snapshotId, uid, inventory) { readProfileConfig(backend, it) }
        check(tx.storageBinding() == binding && tx.destinationFingerprint(listOf(mod.folderName)) == digest)
        return review.copy(provider = backend.id, storageBinding = binding, existingDigest = digest)
    }

    @Synchronized fun restoreProfileConfig(review: ProfileConfigReview, stopped: Boolean, observation: GameSessionObservation) {
        check(ModOrganization.permitsReviewedWrite(stopped, observation)) { "Stop the game before config restore" }
        check(previewProfileConfig(review.snapshotId, review.item.uniqueId) == review) { "Config or storage changed; review again" }
        if (review.currentDigest == review.item.digest) return
        val backend = archiveBackend(requireNotNull(review.provider))
        val tx = ModBatchTransaction(context.filesDir, modsDir, backend)
        val digest = requireNotNull(review.existingDigest)
        val binding = requireNotNull(review.storageBinding)
        val temp = Files.createTempDirectory(context.cacheDir.toPath(), "config-restore-").toFile()
        try {
            val source = File(temp, "mod")
            backend.exportSnapshot(review.folder, digest) { exported ->
                check(exported.files.copyRecursively(source, overwrite = false))
                check(DirectBatchPhysicalBackend(modsDir).treeHash(source) == exported.expectedHash)
            }
            val original = ModConfigBytes.read(source)
            profileConfigs.retainBeforeRestore(review, original)
            File(source, "config.json").writeBytes(profileConfigs.reviewedBytes(review))
            val hash = DirectBatchPhysicalBackend(modsDir).treeHash(source)
            check(tx.install(listOf(BatchModEntry(review.folder, source, exactSourceHash = hash)),
                snapshot = { safety.snapshot(it) }, expectedExistingDigest = digest, expectedStorageBinding = binding) == 1)
            publishInventoryChange(listOfNotNull(displaySnapshot?.mods?.singleOrNull { it.folderName == review.folder }
                ?.copy(hasConfig = true)).takeIf { it.isNotEmpty() }, provider = backend.id)
        } finally { temp.deleteRecursively() }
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
        check(recoverProfileTransactions()) { "Profile recovery needs manual inspection" }
        check(safety.recover()) { "Mod operation recovery needs manual inspection" }
        val current = scanBulkInventoryNoMigrations()
        val preview = ModSelectionPolicy.preview(current, requestedIds, enable,
            maxInventory = ModSelectionPolicy.MAX_SELECTION).copy(productionInventory = production)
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
        check(recoverProfileTransactions()) { "Profile recovery requires manual inspection" }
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

    /** Private journal status only; no provider selection or filesystem mutation. */
    @Synchronized fun pendingStorageRecovery(): List<String> = buildList {
        if (batchTransactions.hasPendingRecovery()) add("Archive / snapshot")
        if (profileFolderJournal.hasPendingRecovery() || profileTransactions.hasPendingRecovery()) add("Profile switch")
        if (safety.hasPendingRecovery()) add("Legacy mod operation")
        if (bulkTransactions.hasPendingRecovery()) add("Organization (recover in Organize)")
    }

    @Synchronized fun recoverReviewedStorage(stopped: Boolean, observation: GameSessionObservation) {
        check(ModOrganization.permitsReviewedWrite(stopped, observation)) { "Fully close the game before recovery" }
        check(!bulkTransactions.hasPendingRecovery()) { "Recover the interrupted organization in Organize first" }
        check(recoverArchiveBatch()) { "Archive recovery unresolved; reconnect original provider" }
        check(recoverProfileTransactions()) { "Profile recovery unresolved; reconnect original provider" }
        check(safety.recover()) { "Legacy operation requires manual inspection" }
        publishInventoryChange()
    }

    private fun recoverBeforeOrganization() {
        check(bulkTransactions.recover()) { "Interrupted organization requires stopped-game recovery in Organize" }
        check(recoverArchiveBatch()) { "Batch recovery requires manual inspection" }
        check(recoverProfileTransactions()) { "Profile recovery requires manual inspection" }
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
        val scope = runCatching { bindingFor(archiveBackend(inventory.provider))?.key }.getOrNull()
        return inventory.copy(scope = scope, hasUndo = inventory.hasUndo ||
            (privilegedOrganizationAllowed() && previous != null && previous in PrivilegedFolderBackend.candidates(context)))
    }

    private fun physicalWitness(review: BulkFolderReview): String {
        val value = buildString {
            append(review.kind.name); append('\u0000')
            append(review.inventoryFingerprint); append('\u0000'); append(review.rootWitness)
            append('\u0000'); append(review.rootKey); append('\u0000'); append(review.provider)
            append('\u0000'); append(review.undoReceiptDigest)
            review.moves.forEachIndexed { i, move ->
                append('\u0000'); append(move.from); append('\u0000'); append(move.to)
                append('\u0000'); append(review.sourceHashes[i])
                if (review.manifestFingerprints.isNotEmpty()) { append('\u0000'); append(review.manifestFingerprints[i]) }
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
        ModOrganization.validatePaths(current)
        if (request.expectedScope != null) check(bindingFor(archiveBackend(inventory.provider))?.key == request.expectedScope) {
            "Mods storage changed; refresh folders before retrying"
        }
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
        ModOrganization.validatePaths(current)
        if (approved.request.expectedScope != null) check(bindingFor(archiveBackend(inventory.provider))?.key == approved.request.expectedScope) {
            "Mods storage changed; refresh folders before retrying"
        }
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
        return engine.applyOrganization(held.second, fingerprint).also { if (it > 0) publishFolderMoves(held.second.moves, held.second.provider) }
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
        val now = ModSelectionPolicy.preview(current, approved.selectedIds.toSet(), approved.intendedEnable, ModSelectionPolicy.MAX_SELECTION)
        check(now.blockers.isEmpty() && now.steps == approved.steps && now.selectedIds == approved.selectedIds &&
            now.inventoryFingerprint == approved.inventoryFingerprint &&
            held.second.moves == now.steps.map { ProfileFolderMove(it.fromFolder, it.toFolder) }) {
            "Mod inventory or intended operation changed since review"
        }
        return bulkTransactions.applyOrganization(held.second, now.inventoryFingerprint).also { if (it > 0) publishFolderMoves(held.second.moves, "DIRECT") }
    }

    @Synchronized fun enableMod(folderName: String): Boolean {
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(recoverProfileTransactions()) { "Profile recovery needs manual review" }
        check(safety.recover()) { "An interrupted mod operation needs recovery" }
        check(scanInventory(withSize = false).any { it.folderName == folderName }) { "Not a mod folder" }
        val target = ModTreePaths.toggle(folderName, true)
        return if (target == folderName) true else renameMod(folderName, target)
    }

    @Synchronized fun disableMod(folderName: String): Boolean {
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(recoverProfileTransactions()) { "Profile recovery needs manual review" }
        check(safety.recover()) { "An interrupted mod operation needs recovery" }
        check(scanInventory(withSize = false).any { it.folderName == folderName }) { "Not a mod folder" }
        val target = ModTreePaths.toggle(folderName, false)
        return if (target == folderName) true else renameMod(folderName, target)
    }

    /** Resolve a validated Mods-relative path, never a caller-supplied absolute path. */
    private fun safeFolder(name: String): File = ModTreePaths.resolve(modsDir, name)

    /** Known physical move receipts update only paths under the moved folder/category. */
    private fun publishFolderMoves(moves: List<ProfileFolderMove>, provider: String) {
        val snapshot = cachedDisplayInventory() ?: run { publishInventoryChange(); return }
        val cached = snapshot.mods
        val renames = linkedMapOf<String,String>()
        val changed = cached.mapNotNull { mod ->
            val move = moves.firstOrNull { it.from.isNotEmpty() && it.to.isNotEmpty() &&
                (mod.folderName == it.from || mod.folderName.startsWith(it.from + "/")) } ?: return@mapNotNull null
            val path = move.to + mod.folderName.removePrefix(move.from)
            renames[mod.folderName] = path
            mod.copy(folderName = path, folderPath = File(modsDir,path).absolutePath,
                enabled = !ModTreePaths.disabled(path) && !path.endsWith(DISABLED_SUFFIX))
        }
        val categories = InventoryIndexPolicy.categoryPostimage(snapshot.categories, moves)
        // Category-only mutations also publish a new generation. The existing
        // receipt proves the exact path changes; retain all unaffected rows.
        if (changed.isNotEmpty()) publishInventoryChange(changed, renames = renames, provider = provider, categoryPostimage = categories)
        else publishInventoryChange(cached, complete = true, provider = provider, categoryPostimage = categories)
    }

    private fun renameMod(from: String, to: String): Boolean {
        val target = safeFolder(to)
        if (target.exists()) return false
        val source = safeFolder(from)
        check(File(source, "manifest.json").isFile) { "Not a mod folder" }
        return source.renameTo(target).also { if (it) publishFolderMoves(listOf(ProfileFolderMove(from,to)), "DIRECT") }
    }

    data class RemovalReview internal constructor(val folder: String, val uniqueId: String,
        val version: String, val provider: String, val storageBinding: String, val existingDigest: String)

    /** Display-only inventory; the database is never a physical transaction witness. */
    @Synchronized fun listInstalledModsForDisplay(): List<InstalledMod> = listInstalledModsForDisplay(forceManifestRead = true)

    @Synchronized fun listInstalledModsForDisplay(forceManifestRead: Boolean, scoped: Boolean = false): List<InstalledMod> {
        val previous = cachedDisplayInventory()
        val eventGeneration = inventoryEventGeneration.get()
        return try {
            val coverageDue = InventoryReconcilePolicy.coverageDue(android.os.SystemClock.elapsedRealtime(), lastInventoryCoverage)
            val changedPaths = if (!forceManifestRead) dirtyInventoryPaths.entries
                .filter { it.value <= eventGeneration }.map { it.key }.toSet() else emptySet()
            val observation = readInstalledModsForDisplay(forceManifestRead, changedPaths, scoped && !coverageDue)
            val mods = observation.records.map { it.mod }
            val binding = observation.binding
            val indexed = binding?.let {
                runCatching { persistIndex(it, observation.records, categories = observation.categories) }
                    .onFailure { error -> AppLogger.e(TAG, "Inventory index unavailable", error) }.getOrNull()
            }
            val rows = indexed?.mods ?: mods.sortedBy { it.manifest.name.lowercase(Locale.ROOT) }
            val categories = indexed?.categories ?: InventoryIndexPolicy.validCategories(observation.categories +
                InventoryIndexPolicy.parentCategories(rows.map { it.folderName }), rows.map { it.folderName }.toSet())
            if (previous?.mods != rows || previous?.categories != categories || displayBinding != binding) {
                val revision = _inventoryChanges.value.revision + 1
                displaySnapshot = DisplaySnapshot(revision, rows, categories)
                displayBinding = binding
                _inventoryChanges.value = InventoryChange(revision, rows, true)
            } else displaySnapshot = DisplaySnapshot(_inventoryChanges.value.revision, rows, categories)
            displayBinding = binding
            lastInventoryScan = android.os.SystemClock.elapsedRealtime()
            if (!observation.scoped) lastInventoryCoverage = lastInventoryScan
            dirtyInventoryPaths.entries.forEach { entry ->
                if (entry.value <= eventGeneration) dirtyInventoryPaths.remove(entry.key,entry.value)
            }
            inventoryDirty.set(dirtyInventoryPaths.isNotEmpty() || inventoryEventGeneration.get() != eventGeneration)
            updateInventoryWatches()
            rows
        } catch (failure: Exception) {
            // Failed observation is not an empty inventory. Keep disk cache for later
            // same-scope recovery, but revoke the in-process confirmed view.
            displaySnapshot = null
            displayBinding = null
            inventoryDirty.set(true)
            inventoryWatcher.clear()
            _inventoryChanges.value = InventoryChange(_inventoryChanges.value.revision + 1)
            throw failure
        }
    }

    private data class DisplayObservation(val binding: InventoryBinding?, val records: List<InventoryRecord>, val categories: Set<String> = emptySet(), val scoped: Boolean = false)

    private fun readInstalledModsForDisplay(forceManifestRead: Boolean, changedPaths: Set<String>, allowScope: Boolean): DisplayObservation {
        check(recoverArchiveBatch()) { "Mod transaction recovery requires manual inspection" }
        val backend = runCatching { archiveBackend() }.getOrElse { failure ->
            // Readable storage need not grant write authority.
            if (LocalFolderReadPolicy.state(modsDir) == LocalFolderState.READABLE) {
                check(pendingStorageRecovery().isEmpty()) { "Storage recovery requires the original provider" }
                return observeDirectDisplay(DirectBatchPhysicalBackend(modsDir), forceManifestRead, changedPaths, allowScope)
            }
            if (LocalFolderReadPolicy.state(modsDir) == LocalFolderState.MISSING &&
                !bulkTransactions.hasPendingRecovery() && !profileTransactions.hasPendingRecovery() && !profileFolderJournal.hasPendingRecovery() &&
                !safety.hasPendingRecovery()) return DisplayObservation(null, emptyList())
            throw failure
        }
        return if (backend is PrivilegedArchiveBackend) {
            check(recoverProfileTransactions()) { "Profile recovery requires manual inspection" }
            val binding = bindingFor(backend)
            val prior = binding?.let(::readIndex)
            val audit = auditPaths(binding, prior, forceManifestRead)
            val display = backend.reconcileDisplayInventory(modsDir.absolutePath, prior, forceManifestRead, audit.paths)
            check(bindingFor(backend) == binding) { "Mods provider changed during observation" }
            auditAfter = audit.next
            inventoryWork.directDisplay(false, display.manifestsRead, display.reused, display.manifestReadBytes)
            LocalLibraryTrace.counters(inventoryWork.snapshot())
            DisplayObservation(binding, display.records, display.categories)
        } else {
            check(bulkTransactions.recover() && recoverProfileTransactions() && safety.recover()) {
                "Mod transaction recovery requires manual inspection"
            }
            observeDirectDisplay(backend, forceManifestRead, changedPaths, allowScope)
        }
    }

    private fun auditPaths(binding: InventoryBinding?, prior: InventoryImage?, force: Boolean): InventoryReconcilePolicy.Audit {
        if (auditBinding != binding) { auditBinding = binding; auditAfter = null }
        if (force) return InventoryReconcilePolicy.Audit(emptySet(), null)
        return InventoryReconcilePolicy.audit(prior?.records.orEmpty().map { it.mod.folderName }, auditAfter)
    }

    private fun observeDirectDisplay(backend: BatchPhysicalBackend, forceManifestRead: Boolean, changedPaths: Set<String>, allowScope: Boolean): DisplayObservation {
        val binding = bindingFor(backend)
        val prior = binding?.let(::readIndex)
        val canScope = allowScope &&
            binding != null && displayBinding == binding && prior != null && cachedDisplayInventory()?.mods == prior.mods
        val audit = if (!canScope || changedPaths.isEmpty()) auditPaths(binding, prior, forceManifestRead) else InventoryReconcilePolicy.Audit(emptySet(), auditAfter)
        val observation = DirectInventoryObservation.observe(modsDir, prior, forceManifestRead, changedPaths, audit.paths, canScope) {
            displayManifestCache.parse(it, parser::parse)
        }
        inventoryWork.directDisplay(observation.scoped, observation.manifestsRead, observation.reused, observation.manifestReadBytes)
        LocalLibraryTrace.counters(inventoryWork.snapshot())
        check(bindingFor(backend) == binding) { "Mods root changed during observation" }
        // Legacy suffix folders remain disabled; display never migrates/renames them.
        auditAfter = audit.next
        return DisplayObservation(binding, observation.records, observation.categories, observation.scoped)
    }

    /** Direct command authorization is separate from process observation.
     * A positive game observation blocks writes; absence is not a lock on game launch.
     */
    suspend fun requireDirectMutationAllowed() {
        if (!com.sdvsync.BuildConfig.CBNX_LAB) {
            check(installation.observeGameSession(context) != GameSessionObservation.RUNNING) {
                "Close Cinderbox and Stardew Valley before changing game files."
            }
        }
    }

    @Synchronized fun previewRemoval(folder: String, uniqueId: String): RemovalReview {
        check(recoverArchiveBatch()) { "Mod transaction recovery requires manual inspection" }
        check(!bulkTransactions.hasPendingRecovery() && !profileTransactions.hasPendingRecovery() && !profileFolderJournal.hasPendingRecovery() &&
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

    data class SnapshotRestoreReview internal constructor(val snapshotId: String, val folder: String,
        val uniqueId: String, val version: String, val sourceHash: String, val provider: String,
        val storageBinding: String, val existingDigest: String, val replacing: Boolean)

    @Synchronized fun previewSnapshotRestore(id: String): SnapshotRestoreReview {
        recoverBeforeOrganization()
        val source = safety.snapshotSource(id)
        val manifest = requireNotNull(parser.parse(File(source.files, "manifest.json").readText()))
        val backend = archiveBackend()
        val tx = ModBatchTransaction(context.filesDir, modsDir, backend)
        val binding = tx.storageBinding()
        val digest = tx.destinationFingerprint(listOf(source.name))
        val inventory = scanInventoryForReview(setOf(manifest.uniqueID.lowercase(Locale.ROOT)), backend as? PrivilegedArchiveBackend).mods
        check(inventory.none { it.manifest.uniqueID.equals(manifest.uniqueID, true) && it.folderName != source.name })
        val target = inventory.singleOrNull { it.folderName == source.name }
        check(target == null || target.manifest.uniqueID.equals(manifest.uniqueID, true)) { "Snapshot target belongs to another mod" }
        val present = if (backend is PrivilegedArchiveBackend) backend.inspect(source.name).exists else {
            val file = safeFolder(source.name)
            if (Files.exists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) true
            else { check(Files.notExists(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)); false }
        }
        check(present == (target != null)) { "Snapshot destination is not an unambiguous mod folder" }
        check(tx.storageBinding() == binding && tx.destinationFingerprint(listOf(source.name)) == digest)
        return SnapshotRestoreReview(id, source.name, manifest.uniqueID, manifest.version, source.expectedHash,
            backend.id, binding, digest, present)
    }

    @Synchronized fun restoreReviewedSnapshot(review: SnapshotRestoreReview, stopped: Boolean): Boolean {
        check(stopped && previewSnapshotRestore(review.snapshotId) == review) { "Close the game and review changed snapshot or destination again" }
        val backend = archiveBackend(review.provider)
        val tx = ModBatchTransaction(context.filesDir, modsDir, backend)
        val source = safety.snapshotSource(review.snapshotId)
        check(source.expectedHash == review.sourceHash && source.name == review.folder)
        check(tx.install(listOf(BatchModEntry(review.folder, source.files, exactSourceHash = review.sourceHash)),
            snapshot = { safety.snapshot(it) }, expectedExistingDigest = review.existingDigest,
            expectedStorageBinding = review.storageBinding) == 1)
        val parsed = runCatching { parser.parse(File(source.files, "manifest.json").readText()) }.getOrNull()
        val restored = if (backend.id == "DIRECT") runCatching { parseMod(safeFolder(review.folder), withSize = false) }.getOrNull()
            else parsed?.let { InstalledMod(it, review.folder, File(modsDir,review.folder).absolutePath,
                !ModTreePaths.disabled(review.folder) && !review.folder.endsWith(DISABLED_SUFFIX)) }
        publishInventoryChange(restored?.let(::listOf), provider = backend.id)
        return true
    }

    @Synchronized fun createReviewedSnapshot(review: RemovalReview, stopped: Boolean): ModSnapshot {
        check(stopped && previewRemoval(review.folder, review.uniqueId) == review) { "Mod or provider changed; review again" }
        val backend = archiveBackend(review.provider)
        val tx = ModBatchTransaction(context.filesDir, modsDir, backend)
        check(tx.storageBinding() == review.storageBinding)
        var result: ModSnapshot? = null
        backend.exportSnapshot(review.folder, review.existingDigest) { result = safety.snapshot(it) }
        return requireNotNull(result)
    }

    @Synchronized fun removeReviewed(review: RemovalReview, stopped: Boolean): Boolean {
        check(stopped) { "Close Cinderbox and Stardew Valley before removal" }
        check(previewRemoval(review.folder, review.uniqueId) == review) { "Mod or storage changed; review removal again" }
        val backend = archiveBackend(review.provider)
        val transaction = ModBatchTransaction(context.filesDir, modsDir, backend)
        check(transaction.remove(review.folder, { source -> safety.snapshot(source) },
            review.existingDigest, review.storageBinding) == 1)
        publishInventoryChange(emptyList(), removed = setOf(review.folder), provider = backend.id)
        return true
    }

    /** Remove one validated mod folder, never an arbitrary path. */
    @Synchronized fun removeMod(folderName: String): Boolean {
        check(bulkTransactions.recover()) { "Bulk recovery requires manual inspection" }
        check(recoverArchiveBatch()) { "Mod batch recovery requires manual inspection" }
        check(recoverProfileTransactions()) { "Profile recovery needs manual review" }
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
            publishInventoryChange(emptyList(), removed = setOf(folderName), provider = "DIRECT")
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
                                       approvedProvider: String? = null, stopped: Boolean = false,
                                       checkImportDependencies: Boolean = false, beforeCommit: () -> Unit = {}): InstallResult {
        val tempDir = Files.createTempDirectory(context.cacheDir.toPath(), "m9_extract_").toFile()
        try {
            // The approval includes ZIP bytes, all target actions AND original folder bytes.
            val plan = prepareArchivePlan(zipFile, tempDir, mode, category, replacementOverrides, approvedProvider, checkImportDependencies)
            val currentReview = plan.preview
            check(currentReview.approvalKey == approvedReviewKey) {
                "Mod archive or installed files changed since review; review again"
            }
            check(currentReview.dependencyBlock == null) { currentReview.dependencyBlock.orEmpty() }
            beforeCommit()
            return InstallResult.Success(commitArchivePlan(plan, stopped))
        } catch (e: Exception) {
            AppLogger.e(TAG, "Atomic mod archive installation rejected", e)
            return InstallResult.Error(e.message ?: "Batch installation failed")
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun commitArchivePlan(plan: ArchivePlan, stopped: Boolean): List<InstalledMod> {
        val currentReview = plan.preview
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
                if (remote == null) entries.mapNotNull { parseMod(safeFolder(it.targetName), withSize = false) }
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
            publishInventoryChange(installed.takeIf { it.size == entries.size }, provider = plan.backend.id)
            check(installed.size == entries.size) { "Committed mods require inventory verification" }
            AppLogger.i(TAG, "Installed mod archive as an atomic batch ($count mods)")
            return installed
    }

    /** The exact fresh plan is both the evidence and the commit input; no second extraction. */
    @Synchronized internal fun installRequestedArchive(zipFile: File, source: String, modId: String,
        fileId: String, expectedScope: String, expectedDigest: String? = null,
        mode: ModReplacementMode = ModReplacementMode.CLEAN_REPLACE,
        beforeCommit: () -> Unit): RequestedArchiveOutcome {
        var committing = false
        val temporary = Files.createTempDirectory(context.cacheDir.toPath(), "mod_requested_").toFile()
        try {
            if (workspaceDeploymentScope() != expectedScope)
                return RequestedArchiveOutcome.Deferred("Original Mods storage is unavailable.", true)
            val plan = prepareArchivePlan(zipFile, temporary, mode, "", emptyMap())
            val preview = plan.preview
            check(expectedDigest == null || preview.sha256 == expectedDigest) { "Archive checksum changed" }
            val updates = AdvancedUpdateStore(context)
            val dependencies = DependencyQueue(context)
            return updates.withRequestedBinding(source, modId, fileId, plan.inventory, preview.storageBinding) { exactUpdate, waiting, pins ->
                if (waiting) return@withRequestedBinding RequestedArchiveOutcome.Deferred("Finish earlier update queue entries first.", true)
                dependencies.withExactBinding(source, modId, fileId) { dependency, previous ->
                    val block = AutomaticArchivePolicy.check(preview, plan.inventory, source, modId,
                        exactUpdate, dependency, previous, pins, plan.invalidIds)
                    if (block != null) RequestedArchiveOutcome.Deferred(block.message, block.retryable, block.enablePrerequisites, plan.inventory)
                    else {
                        updates.verify(plan.inventory, source, modId, fileId, preview)
                        check(workspaceDeploymentScope() == expectedScope) { "Mods storage changed during install" }
                        beforeCommit()
                        committing = true
                        val installed = commitArchivePlan(plan, stopped = false)
                        updates.recordCommitted(source, modId, fileId, preview, installed)
                        RequestedArchiveOutcome.Installed(installed)
                    }
                }
            }
        } catch (e: Exception) {
            AppLogger.e(TAG, "Requested mod archive rejected", e)
            val message = e.message?.replace(Regex("[\\r\\n]+"), " ")?.take(260) ?: "Archive installation failed"
            return if (committing) RequestedArchiveOutcome.Uncertain(message)
                else RequestedArchiveOutcome.Deferred(message, e is ArchiveGameDeferred || e is ArchiveProfileDeferred)
        } finally { temporary.deleteRecursively() }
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
