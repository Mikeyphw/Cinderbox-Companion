package com.sdvsync.ui.viewmodels

import com.sdvsync.diagnostics.WorkspaceActivity
import com.sdvsync.diagnostics.WorkspaceActivityKind
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sdvsync.installation.InstallationLayoutEvents
import com.sdvsync.logging.AppLogger
import com.sdvsync.mods.WorkspaceDeployment
import com.sdvsync.rootprofiles.RootWorkspaceSelection
import com.sdvsync.rootprofiles.RootWorkspaceStore
import com.sdvsync.rootprofiles.RootWorkspacePolicy
import com.sdvsync.rootprofiles.RootProfileOperations
import com.sdvsync.rootprofiles.RootStoreInventory
import com.sdvsync.rootprofiles.RootProfileAction
import com.sdvsync.rootprofiles.RootProfileClient
import com.sdvsync.rootprofiles.RootProfilePlan
import com.sdvsync.mods.ModDataStore
import com.sdvsync.mods.LocalFolderGrouping
import com.sdvsync.mods.LocalFolderHierarchy
import com.sdvsync.mods.LocalFolderProjection
import com.sdvsync.mods.LocalFolderRow
import com.sdvsync.mods.LocalFolderGroup
import com.sdvsync.mods.FolderExpansion
import com.sdvsync.mods.ModUpdatePolicy
import com.sdvsync.mods.ModUpdateObservation
import com.sdvsync.mods.ModFileManager
import com.sdvsync.mods.RequestedArchiveOutcome
import com.sdvsync.mods.ArchiveGameDeferred
import com.sdvsync.mods.ArchiveProfileDeferred
import com.sdvsync.mods.ModDownloadPreferences
import com.sdvsync.mods.ProfileWorkspacePolicy
import com.sdvsync.mods.ProfileInstallPreference
import com.sdvsync.mods.LocalModSortPolicy
import com.sdvsync.mods.LocalModSearch
import com.sdvsync.mods.LocalSearchField
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.ensureActive
import com.sdvsync.mods.ModCompatibility
import com.sdvsync.mods.ModHealth
import com.sdvsync.mods.ConflictScan
import com.sdvsync.mods.AdvancedUpdateStore
import com.sdvsync.mods.AdvancedLoadoutPolicy
import com.sdvsync.mods.LoadoutPlan
import com.sdvsync.mods.ProfileSwitchReceipt
import com.sdvsync.mods.ProfileConfigBackup
import com.sdvsync.mods.ProfileConfigReview
import com.sdvsync.installation.InstallationCapability
import com.sdvsync.installation.InstallationLocation
import com.sdvsync.local.PlatformStoragePaths
import com.sdvsync.mods.models.SaveModAssociation
import com.sdvsync.mods.DependencyQueue
import com.sdvsync.mods.DependencyFile
import com.sdvsync.mods.ModDependencyPlanner
import com.sdvsync.mods.ModHealthReport
import com.sdvsync.mods.SmapiLogReport
import com.sdvsync.mods.LocalSelectionIdentity
import com.sdvsync.mods.LocalLibraryTrace
import com.sdvsync.mods.ModSelectionPolicy
import com.sdvsync.mods.OrganizationInventory
import com.sdvsync.mods.OrganizationRequest
import com.sdvsync.mods.OrganizationPreview
import com.sdvsync.mods.ModGroupMode
import com.sdvsync.mods.GameSessionObservation
import com.sdvsync.mods.GameSessionSafety
import com.sdvsync.mods.ModBulkPreview
import com.sdvsync.mods.ModCompatibilityIssue
import com.sdvsync.mods.ModProfilePreview
import com.sdvsync.mods.ModArchivePreview
import com.sdvsync.mods.ModReplacementMode
import com.sdvsync.mods.ModReplacementChoices
import com.sdvsync.mods.UserscriptInstallPolicyStore
import com.sdvsync.mods.UserscriptInstallPolicyStore.Edit
import java.util.Locale
import com.sdvsync.NxmAdmissionRuntime
import com.sdvsync.mods.api.NxmRecoveryPolicy
import com.sdvsync.mods.ModReviewQueue
import com.sdvsync.mods.ModDownloadJournal
import com.sdvsync.mods.ModSnapshot
import com.sdvsync.mods.api.SmapiUpdateChecker
import com.sdvsync.mods.models.InstallResult
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModProfile
import com.sdvsync.mods.profile.PortableProfileCodec
import java.util.UUID
import com.sdvsync.mods.models.ModUpdateInfo
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ModOrganizationState(
    val inventory: OrganizationInventory? = null,
    val preview: OrganizationPreview? = null,
    val loading: Boolean = false,
    val committing: Boolean = false,
    val recoveryPending: Boolean = false,
    val observation: GameSessionObservation? = null,
    val message: String? = null,
    val error: String? = null
)

data class ModHealthState(
    val report: ModHealthReport? = null,
    val log: SmapiLogReport? = null,
    val scanning: Boolean = false,
    val importingLog: Boolean = false,
    val scanError: String? = null,
    val logError: String? = null,
    val dependencyFiles: List<DependencyFile> = emptyList(),
    val queueBusy: Boolean = false,
    val queueError: String? = null,
    val conflicts: ConflictScan? = null,
    val scanningConflicts: Boolean = false,
    val conflictError: String? = null
)

typealias ModSortOrder = com.sdvsync.mods.ModSortOrder

enum class ModFilter { ALL, ENABLED, DISABLED, HAS_UPDATE, HAS_CONFIG }

data class LocalModAction(
    val mod: InstalledMod,
    val backup: Boolean,
    val busy: Boolean = true,
    val review: ModFileManager.RemovalReview? = null,
    val error: String? = null
)

data class ModManagerState(
    val localModAction: LocalModAction? = null,
    val installedMods: List<InstalledMod> = emptyList(),
    val updates: Map<String, ModUpdateInfo> = emptyMap(),
    val rawUpdates: Map<String, ModUpdateInfo> = emptyMap(),
    val ignoredUpdates: Map<String, ModUpdateInfo> = emptyMap(),
    val showIgnoredUpdates: Boolean = false,
    val updateError: String? = null,
    val updateObservations: Map<String, ModUpdateObservation> = emptyMap(),
    val lastUpdateCheckMs: Long = 0L,
    val isLoading: Boolean = true,
    val inventoryReconciling: Boolean = false,
    val isCheckingUpdates: Boolean = false,
    val error: String? = null,
    val importMessage: String? = null,
    val isImportingArchive: Boolean = false,
    val pendingPreview: ModArchivePreview? = null,
    val pendingLabel: String = "",
    val pendingModId: String = "",
    val pendingFileId: String = "",
    val pendingDigest: String = "",
    val pendingJobId: String = "",
    val pendingSource: String = "",
    val pendingBatchManaged: Boolean? = null,
    val pendingQueueId: String? = null,
    val pendingReceiptReady: Boolean = false,
    val pendingReviewError: String? = null,
    val pendingReplacement: ModReplacementMode? = null,
    val pendingCategory: String = "",
    val pendingBatchPolicy: UserscriptInstallPolicyStore.Snapshot? = null,
    val pendingPolicyReady: Boolean = true,
    val isPreparingReview: Boolean = false,
    val hasPendingReview: Boolean = false,
    val isApplyingReview: Boolean = false,
    val snapshots: List<ModSnapshot> = emptyList(),
    val isLoadingSnapshots: Boolean = false,
    val isRestoringSnapshot: Boolean = false,
    val snapshotError: String? = null,
    val sortOrder: ModSortOrder = ModSortOrder.NAME,
    val sortReversed: Boolean = false,
    val groupBySort: Boolean = false,
    val sectionStarts: Map<String, String> = emptyMap(),
    val folderGrouping: LocalFolderGrouping = LocalFolderGrouping.PHYSICAL,
    val folderScope: String? = null,
    val physicalCategories: Set<String> = emptySet(),
    val folderExpansion: FolderExpansion = FolderExpansion(),
    val folderProjection: LocalFolderProjection = LocalFolderProjection(),
    val recordedInstallDates: Map<String, Long> = emptyMap(),
    val filter: ModFilter = ModFilter.ALL,
    val searchQuery: String = "",
    val searchFields: Set<LocalSearchField> = setOf(LocalSearchField.NAME),
    val updatableOnly: Boolean = false,
    val displayedMods: List<InstalledMod> = emptyList(),
    val projectionPending: Boolean = false,
    val groupMode: ModGroupMode = ModGroupMode.ALL,
    val selectionMode: Boolean = false,
    val selectedModIds: Set<String> = emptySet(),
    val expandedLocalRows: Set<String> = emptySet(),
    val bulkPreview: ModBulkPreview? = null,
    val isPreparingBulkPreview: Boolean = false,
    val isApplyingBulkSelection: Boolean = false,
    val isCheckingGameStatus: Boolean = false,
    val gameStatusForBulk: GameSessionObservation? = null,
    val profiles: List<ModProfile> = emptyList(),
    val activeProfileName: String? = "Default",
    val activeProfileId: String = ProfileWorkspacePolicy.DEFAULT_ID,
    val selectedProfileId: String = ProfileWorkspacePolicy.DEFAULT_ID,
    val selectedProfileName: String = "Default",
    val rootWorkspace: RootWorkspaceSelection = RootWorkspaceSelection(),
    val rootOperationBusy: Boolean = false,
    val rootInventorySummary: String? = null,
    val rootInventoryIssue: Boolean = false,
    val rootInventoryChecking: Boolean = false,
    val deployment: WorkspaceDeployment? = null,
    val deploymentAutomatic: Boolean = true,
    val deploymentUndoAvailable: Boolean = false,
    val profileRecoveryPending: Boolean = false,
    val profileTransitionActive: Boolean = false,
    val pendingMembership: Map<String, Boolean> = emptyMap(),
    val membershipApplying: Boolean = false,
    val membershipErrors: Map<String, Pair<Boolean, String>> = emptyMap(),
    val autoEnableNewMods: Boolean = true,
    val isApplyingProfile: Boolean = false,
    val compatibilityIssues: List<ModCompatibilityIssue> = emptyList(),
    val profileMessage: String? = null,
    val pendingPortableProfile: PortableProfileReview? = null
) {
    val rootProfile: ModProfile? get() = if (rootWorkspace.enabled) rootWorkspace.profile(profiles) else null
    val effectiveProfileName: String get() = if (rootWorkspace.enabled) rootProfile?.name ?: "Select root profile" else selectedProfileName
    fun effectiveEnabled(mod: InstalledMod): Boolean = if (rootWorkspace.enabled)
        rootProfile?.enabledModIds?.contains(ModSelectionPolicy.normalized(mod.manifest.uniqueID)) == true
        else pendingMembership[ModSelectionPolicy.normalized(mod.manifest.uniqueID)] ?: mod.enabled
    internal fun effectiveMembership(): Map<String, Boolean> {
        if (!rootWorkspace.enabled) return pendingMembership
        val ids = rootProfile?.enabledModIds.orEmpty()
        return installedMods.associate { ModSelectionPolicy.normalized(it.manifest.uniqueID).let { id -> id to (id in ids) } }
    }

    internal fun matchesReceipt(receipt: ModReviewQueue.Receipt): Boolean =
        pendingReceiptReady && pendingJobId == receipt.jobId && pendingDigest == receipt.sha256 &&
            pendingModId == receipt.modId && pendingFileId == receipt.fileId &&
            pendingSource == receipt.source && pendingLabel == receipt.name &&
            pendingBatchManaged == receipt.batchManaged && pendingQueueId == receipt.queueId

    val canDiscardReviewed: Boolean get() = hasPendingReview && pendingReceiptReady && !isPreparingReview && !isApplyingReview
    val canInstallReviewed: Boolean get() = canDiscardReviewed &&
        pendingPolicyReady && pendingPreview?.dependencyBlock == null &&
        pendingPreview?.replacementChoicesComplete(pendingReplacement) == true
}

/** The import candidate is metadata only and never implies any mod action. */
data class AdvancedLoadoutState(
    val profiles: List<ModProfile>,
    val mods: List<InstalledMod>,
    val saves: List<String>,
    val saveBindings: Map<String, String>,
    val saveError: String?,
    val undo: ProfileSwitchReceipt?,
    val undoError: String?,
    val backups: List<ProfileConfigBackup>,
    val backupError: String?,
    val inventoryError: String? = null
)

data class PortableProfileReview(
    val profile: ModProfile,
    val missingMods: List<String>,
    val blockers: List<String>,
    val proposedChanges: Int,
    val inventoryFingerprint: String,
    val nameTaken: Boolean
)

data class WorkspaceProfileReview(val source: ModProfile, val plan: LoadoutPlan, val activeId: String, val retainedMissingIds: Set<String> = emptySet(), val observed: List<InstalledMod>? = null, val deployment: WorkspaceDeployment? = null, val logicalIds: Set<String>? = null)

class ModManagerViewModel(
    private val context: Context,
    private val fileManager: ModFileManager,
    private val dataStore: ModDataStore,
    private val updateChecker: SmapiUpdateChecker
) : ViewModel() {

    companion object {
        private val batchImportActive = java.util.concurrent.atomic.AtomicBoolean(false)
        private val durableImportRunning = MutableStateFlow(false)
        // Imports survive navigation away from the picker; the journal survives process death.
        private val durableImportScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        @Volatile private var durableImportJob: kotlinx.coroutines.Job? = null
        private const val TAG = "ModManagerVM"
        private val workspaceProfileLock = kotlinx.coroutines.sync.Mutex()
        private val workspaceProfileActive = MutableStateFlow(false)
    }

    private val pending = ModReviewQueue(context.filesDir)
    private val importJournal = com.sdvsync.mods.ArchiveImportJournal(context)
    val importRevision = com.sdvsync.mods.ArchiveImportJournal.revision
    val persistentImportRunning = durableImportRunning.asStateFlow()
    fun savedImportSummary(): String? = runCatching { importJournal.read()?.let {
        "${it.cursor}/${it.uris.size} source(s) · ${it.staged} archive part(s) queued · ${it.duplicates} duplicate(s) skipped"
    } }.getOrElse { "Import recovery record unavailable" }
    fun pauseArchiveImport() {
        runCatching { importJournal.setPaused(true) }
        durableImportJob?.cancel()
    }
    fun discardSavedImport() {
        if (!batchImportActive.compareAndSet(false, true)) return
        durableImportScope.launch {
            try {
                runCatching { importJournal.read()?.let { plan -> importJournal.clear(plan); pending.forgetImportAdmissions(plan.id) } }
                    .onFailure { _state.update { state -> state.copy(importMessage = "Cannot discard saved import") } }
            } finally { batchImportActive.set(false) }
        }
    }
    fun resumeSavedImport() { durableArchiveImport(null, false) }
    suspend fun recoverImportOnStartup(): Unit = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (runCatching { importJournal.read() != null && !importJournal.isPaused() &&
                    (!importJournal.waitingForQueue() || pending.pendingCount() < 24) }.getOrDefault(false))
            durableArchiveImport(null, false)
        Unit
    }
    suspend fun recoverImportWhenQueueHasRoom(): Unit = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (runCatching { importJournal.waitingForQueue() && !importJournal.isPaused() &&
                    importJournal.read() != null && pending.pendingCount() < 24 }.getOrDefault(false))
            durableArchiveImport(null, false)
        Unit
    }
    fun skippableImportSource(): Int? = runCatching { importJournal.skippableSource() }.getOrNull()
    fun skipImportSource(index: Int) {
        if (!batchImportActive.compareAndSet(false, true)) return
        durableImportScope.launch {
            val skipped = try {
                runCatching {
                    check(importJournal.skippableSource() == index)
                    importJournal.skipCurrent()
                }.onFailure { _state.update { state -> state.copy(importMessage = "Could not skip source: ${it.message}") } }
            } finally { batchImportActive.set(false) }
            if (skipped.isSuccess) resumeSavedImport()
        }
    }

    fun recoveryImportSource(): Int? = runCatching {
        importJournal.read()?.takeUnless { it.folder }?.let { importJournal.unavailableSource() }
    }.getOrNull()
    fun reselectImportSource(index: Int, uri: Uri) {
        if (batchImportActive.get()) return
        runCatching { importJournal.reselect(index, uri) }
            .onSuccess { resumeSavedImport() }
            .onFailure { _state.update { state -> state.copy(importMessage = "Could not reconnect source: ${it.message}") } }
    }

    /** SAF and browser shares enter the same durable, explicit review pipeline. */
    fun importPersistentArchives(uris: List<Uri>, folder: Boolean = false) {
        if (!durableArchiveImport(uris.distinct(), folder))
            _state.update { it.copy(importMessage = "An import is already running; add files after it pauses or finishes.") }
    }

    fun importSharedArchives(uris: List<Uri>): Boolean = durableArchiveImport(uris.distinct(), false, shared = true)

    private fun durableArchiveImport(uris: List<Uri>?, folder: Boolean, shared: Boolean = false): Boolean {
        if (_state.value.isApplyingReview || !batchImportActive.compareAndSet(false, true)) return false
        _state.update { it.copy(isImportingArchive = true, importMessage = null) }
        durableImportRunning.value = true
        durableImportJob = durableImportScope.launch {
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.MOD_INSTALL)
            com.sdvsync.notifications.OperationNotifications.importProgress(context, null, null)
            var message = "Import paused; resume from Downloads"
            try {
                var plan = if (uris == null) importJournal.read() ?: error("No saved import")
                    else importJournal.create(uris, folder, shared)
                importJournal.setPaused(false)
                importJournal.setWaitingForQueue(false)
                val work = importJournal.work(plan)
                check(work.isDirectory || work.mkdirs()) { "Cannot allocate private import staging" }
                val job = kotlinx.coroutines.currentCoroutineContext()
                fun stageSource(index: Int) {
                    job.ensureActive()
                    if (index == plan.cursor && plan.parts.isNotEmpty()) return
                    val source = importJournal.source(plan, index)
                    if (source.isFile) return
                    val temp = File(work, "source-$index.copy")
                    try {
                        val uri = Uri.parse(plan.uris[index])
                        if (plan.folder) com.sdvsync.mods.BatchArchiveImport.packFolder(context, uri, temp) { job.ensureActive() }
                        else {
                            val input = context.contentResolver.openInputStream(uri)
                                ?: throw java.io.FileNotFoundException("Source unavailable")
                            input.use { stream -> temp.outputStream().use { target ->
                                val buffer = ByteArray(64 * 1024)
                                var total = 0L
                                while (true) {
                                    job.ensureActive()
                                    val count = stream.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    require(total <= com.sdvsync.mods.BatchArchiveImport.MAX_CONTAINER) { "Archive exceeds import limit" }
                                    target.write(buffer, 0, count)
                                }
                                target.fd.sync()
                            } }
                        }
                        require(temp.length() in 1..com.sdvsync.mods.BatchArchiveImport.MAX_CONTAINER)
                        java.io.RandomAccessFile(temp, "rw").use { it.fd.sync() }
                        java.nio.file.Files.move(temp.toPath(), source.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                    } catch (e: SecurityException) {
                        importJournal.markUnavailable(plan, index)
                        error("Cannot read source ${index + 1}; select the file again if needed")
                    } catch (e: java.io.FileNotFoundException) {
                        importJournal.markUnavailable(plan, index)
                        error("Source ${index + 1} is unavailable; select the file again if needed")
                    } finally { temp.delete() }
                }
                // Temporary browser grants are staged immediately, before review backpressure.
                // Persisted picker inputs are copied one at a time to conserve storage.
                if (plan.shared) {
                    for (index in plan.cursor until plan.uris.size) {
                        try { stageSource(index) }
                        catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (e: Exception) {
                            if (index == plan.cursor) throw e
                            break // Earlier sources can still finish before retrying this one.
                        }
                    }
                }
                while (plan.cursor < plan.uris.size) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (plan.parts.isEmpty()) {
                        stageSource(plan.cursor)
                        val normalizedWork = importJournal.normalization(plan)
                        normalizedWork.deleteRecursively()
                        check(normalizedWork.mkdirs()) { "Cannot allocate normalization staging" }
                        val source = importJournal.source(plan, plan.cursor)
                        check(source.isFile) { "Private source missing; reconnect it in Downloads" }
                        val temp = File(normalizedWork, "input.zip")
                        // Keep the durable original intact: format detection may rename it.
                        source.inputStream().use { input -> temp.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                job.ensureActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                output.write(buffer, 0, count)
                            }
                        } }
                        val result = com.sdvsync.mods.BatchArchiveImport.normalize(context,
                            com.sdvsync.mods.BatchArchiveImport.detectFormat(temp), normalizedWork,
                            { job.ensureActive() }, plan.payloads) { done, total ->
                            job.ensureActive()
                            com.sdvsync.notifications.OperationNotifications.importProgress(context, done, total)
                        }
                        // Sync every part before the journal announces it as complete.
                        result.parts.forEach { java.io.RandomAccessFile(it.archive, "rw").use { file -> file.fd.sync() } }
                        if (result.parts.isEmpty()) {
                            val finished = plan
                            plan = importJournal.checkpoint(plan, plan.copy(cursor = plan.cursor + 1,
                                duplicates = plan.duplicates + result.duplicates, payloads = result.payloads))
                            importJournal.source(finished, finished.cursor).delete()
                            normalizedWork.deleteRecursively()
                            continue
                        }
                        plan = importJournal.checkpoint(plan, plan.copy(parts = result.parts.map { it.archive.name },
                            payloads = result.payloads, duplicates = plan.duplicates + result.duplicates))
                    }
                    while (plan.part < plan.parts.size) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val admitted = pending.importAdmitted(plan.jobId)
                        if (!admitted) {
                            // recoverStaged() has already completed any witnessed publication.
                            // A missing admission marker is safe to replay: consumption always
                            // records the marker before deleting the receipt.
                            if (pending.pendingCount() >= 24) {
                                importJournal.setWaitingForQueue(true)
                                error("Review queue full; import will continue when there is room")
                            }
                            val currentWork = importJournal.normalization(plan)
                            val archive = File(currentWork, plan.parts[plan.part]).takeIf { it.isFile }
                                ?: File(work, plan.parts[plan.part]) // existing v1 checkpoints
                            check(archive.isFile) { "Private import archive missing" }
                            pending.enqueue(archive, "Imported source ${plan.cursor + 1} · part ${plan.part + 1}/${plan.parts.size}",
                                "local", "", importKey = plan.jobId, beforeAdmission = {
                                    if (!plan.inFlight) plan = importJournal.checkpoint(plan, plan.copy(inFlight = true))
                                })
                        }
                        val duplicate = pending.importWasDuplicate(plan.jobId)
                        plan = importJournal.checkpoint(plan, plan.copy(part = plan.part + 1,
                            inFlight = false, staged = plan.staged + if (duplicate) 0 else 1,
                            duplicates = plan.duplicates + if (duplicate) 1 else 0))
                        com.sdvsync.notifications.OperationNotifications.importProgress(context, plan.cursor, plan.uris.size)
                    }
                    val finished = plan
                    plan = importJournal.checkpoint(plan, plan.copy(cursor = plan.cursor + 1,
                        parts = emptyList(), part = 0))
                    importJournal.source(finished, finished.cursor).delete()
                    importJournal.normalization(finished).deleteRecursively()
                    finished.parts.forEach { File(work, it).delete() } // v1 layout
                }
                message = "${plan.staged} archive part(s) queued · ${plan.duplicates} duplicate(s) skipped"
                importJournal.clear(plan)
                pending.forgetImportAdmissions(plan.id)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) {
                message = error.message ?: "Import stopped; resume from Downloads"
                AppLogger.e(TAG, "Persistent archive import stopped", error)
            } finally {
                com.sdvsync.notifications.OperationNotifications.endImport(context)
                activity.close()
                _state.update { it.copy(isImportingArchive = false, importMessage = message) }
                batchImportActive.set(false)
                durableImportRunning.value = false
                refreshSafetyState()
            }
        }
        return true
    }

    private val batchPolicies = UserscriptInstallPolicyStore(context.filesDir)
    private val dependencyQueue = DependencyQueue(context)
    private val inventoryGeneration = java.util.concurrent.atomic.AtomicLong()
    private val inventoryLock = Any()
    private var inventoryRevision = -1L
    private var inventoryEpoch = 0L
    private var inventoryLoading = false
    private val deploymentGestures = kotlinx.coroutines.sync.Mutex()
    private var deploymentWorker: kotlinx.coroutines.Job? = null
    private val localInventoryVisible = java.util.concurrent.atomic.AtomicBoolean(false)
    private val rootInventoryAuthorized = java.util.concurrent.atomic.AtomicBoolean(false)
    private val rootInventoryProbe = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var lastRootInventoryProbe = 0L
    private val reviewGeneration = java.util.concurrent.atomic.AtomicLong()
    private val reviewAction = java.util.concurrent.atomic.AtomicBoolean(false)
    private val autoAttempts = mutableMapOf<ModReviewQueue.Receipt, Pair<Long, Long>>()
    private val projectionGeneration = java.util.concurrent.atomic.AtomicLong()
    private var projectionJob: kotlinx.coroutines.Job? = null
    private val listPrefs = context.getSharedPreferences("local_mod_catalog_view_v1", Context.MODE_PRIVATE)
    private fun <T : Enum<T>> savedEnum(key: String, values: List<T>, default: T): T =
        values.firstOrNull { it.name == listPrefs.getString(key, null) } ?: default
    private val _state = MutableStateFlow(ModManagerState(
        autoEnableNewMods = ProfileInstallPreference.autoEnable(context),
        rootWorkspace = RootWorkspaceStore.observe(context).value,
        sortOrder = savedEnum("sort", ModSortOrder.entries, ModSortOrder.NAME),
        sortReversed = listPrefs.getBoolean("reverse", false),
        groupBySort = listPrefs.getBoolean("group", false),
        folderGrouping = savedEnum("folder_grouping", LocalFolderGrouping.entries,
            if (listPrefs.getBoolean("group", false)) LocalFolderGrouping.SORT else LocalFolderGrouping.PHYSICAL),
        filter = savedEnum("filter", ModFilter.entries, ModFilter.ALL),
        groupMode = savedEnum("type", ModGroupMode.entries, ModGroupMode.ALL),
        updatableOnly = listPrefs.getBoolean("updates", false),
        searchFields = listPrefs.getStringSet("search_fields", null)?.let { names ->
            LocalSearchField.entries.filter { it.name in names }.toSet()
        } ?: setOf(LocalSearchField.NAME)
    ))

    // Only presentation preferences; query text and selected rows are session-local.
    private fun saveListPreferences() {
        val state = _state.value
        listPrefs.edit().putString("sort", state.sortOrder.name)
            .putString("folder_grouping", state.folderGrouping.name).putBoolean("reverse", state.sortReversed).putBoolean("group", state.groupBySort)
            .putString("filter", state.filter.name).putString("type", state.groupMode.name)
            .putBoolean("updates", state.updatableOnly)
            .putStringSet("search_fields", state.searchFields.map { it.name }.toSet()).apply()
    }
    val state: StateFlow<ModManagerState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            RootWorkspaceStore.observe(context).collect { root ->
                if (_state.value.rootWorkspace != root) {
                    if (!root.enabled) rootInventoryAuthorized.set(false)
                    _state.update { it.copy(rootWorkspace = root, profileMessage = null,
                        rootInventorySummary = if (root.enabled) it.rootInventorySummary else null,
                        rootInventoryIssue = root.enabled && it.rootInventoryIssue) }
                    updateDisplayedMods()
                }
            }
        }
        viewModelScope.launch {
            RootProfileOperations.state.collect { operation ->
                _state.update { it.copy(rootOperationBusy = operation.busy) }
                if (!operation.busy && operation.result?.success == true && RootWorkspaceStore.observe(context).value.enabled) {
                    rootInventoryAuthorized.set(true)
                    if (localInventoryVisible.get()) refreshPrivateInventory(explicit = false)
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                dataStore.modMetadata.collect { metadata ->
                    val dates = metadata.entries.groupBy { ModSelectionPolicy.normalized(it.key) }
                        .mapNotNull { (id, entries) -> entries.singleOrNull()?.value?.installedAt
                            ?.takeIf { it > 0 }?.let { id to it } }.toMap()
                    if (_state.value.recordedInstallDates != dates) {
                        _state.update { it.copy(recordedInstallDates = dates) }
                        if (_state.value.sortOrder == ModSortOrder.INSTALLED) updateDisplayedMods()
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) { AppLogger.e(TAG, "Recorded installation dates unavailable", e) }
        }
        viewModelScope.launch {
            try {
                dataStore.ensureDefaultProfile()
                dataStore.profileSelection.combine(workspaceProfileActive) { selected, _ ->
                    // Read both current witnesses; do not call a normal pending write interrupted
                    // if the two flows deliver their events in a different order.
                    val latest = if (workspaceProfileActive.value) selected else dataStore.profileSelection.first()
                    latest to workspaceProfileActive.value
                }.collect { (selected, live) ->
                    val active = selected.profiles.single { it.id == selected.activeId }
                    val desired = selected.profiles.single { it.id == selected.desired.profileId }
                    val oldOverlay = _state.value.pendingMembership
                    val oldRootProfile = _state.value.rootProfile
                    kotlinx.coroutines.withContext(Dispatchers.Default) {
                        _state.update { state -> state.copy(profiles = selected.profiles, activeProfileId = active.id,
                            activeProfileName = active.name, selectedProfileId = desired.id, selectedProfileName = desired.name,
                            deployment = selected.deployment, deploymentAutomatic = selected.automatic, deploymentUndoAvailable = selected.canUndo,
                            pendingMembership = deploymentOverlay(selected, state.installedMods),
                            membershipErrors = selected.deployment?.let { draft -> draft.rowErrors.mapValues { (id, message) ->
                                (id in draft.desired.ids(selected.profiles)) to message
                            } }.orEmpty(),
                            profileRecoveryPending = selected.pending && !live, profileTransitionActive = live) }
                    }
                    if (oldOverlay != _state.value.pendingMembership || oldRootProfile != _state.value.rootProfile) updateDisplayedMods()
                    if (localInventoryVisible.get() && selected.deployment?.error == null) startDeploymentWorker()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) { _state.update { it.copy(profileMessage = "Profiles unreadable: ${e.message}") } }
        }
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(4000)
                if (localInventoryVisible.get()) startDeploymentWorker()
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            while (true) {
                kotlinx.coroutines.delay(4000)
                try { resumeRequestedArchive() }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (e: Exception) { AppLogger.e(TAG, "Automatic archive resume blocked", e) }
            }
        }
        viewModelScope.launch {
            InstallationLayoutEvents.changed.collect { installationId ->
                if (installationId != fileManager.installation.id) return@collect
                synchronized(inventoryLock) {
                    inventoryEpoch++
                    inventoryRevision = -1L
                }
                kotlinx.coroutines.withContext(Dispatchers.IO) { fileManager.invalidateDisplayInventory() }
                ensureLocalInventory()
            }
        }
        viewModelScope.launch(Dispatchers.Default) {
            fileManager.inventoryChanges.collect { change ->
                reconcileInventoryChange(change)
                ensureLocalInventory()
            }
        }
        viewModelScope.launch {
            fileManager.inventoryInvalidations.collect {
                kotlinx.coroutines.delay(500)
                if (canReconcileExternalInventory() && fileManager.hasInventoryInvalidation())
                    loadInstalledMods(forceManifestRead = false, scoped = true)
            }
        }
        // FileObserver is best-effort, especially after move/self events or with
        // privileged storage. A bounded foreground pass also catches dropped events.
        viewModelScope.launch {
            while (true) {
                kotlinx.coroutines.delay(5_000)
                if (canReconcileExternalInventory() && fileManager.needsInventoryReconciliation())
                    loadInstalledMods(forceManifestRead = false, scoped = fileManager.hasInventoryInvalidation())
                if (canReconcileExternalInventory() && rootInventoryAuthorized.get() &&
                    android.os.SystemClock.elapsedRealtime() - lastRootInventoryProbe >= 30_000L)
                    refreshPrivateInventory(explicit = false)
            }
        }
    }

    private fun canReconcileExternalInventory(): Boolean =
        localInventoryVisible.get() && !_state.value.membershipApplying &&
            !_state.value.isApplyingBulkSelection && !_state.value.isApplyingReview &&
            !_state.value.isImportingArchive && !_state.value.rootOperationBusy && _state.value.localModAction == null

    private val _health = MutableStateFlow(ModHealthState())
    val health: StateFlow<ModHealthState> = _health.asStateFlow()

    fun scanModHealth() {
        if (_health.value.scanning) return
        _health.update { it.copy(scanning = true, scanError = null, report = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val report = fileManager.scanHealth()
                val queue = runCatching { dependencyQueue.active() }
                _health.update { it.copy(report = report, dependencyFiles = queue.getOrDefault(emptyList()),
                    queueError = if (queue.isFailure) "Saved dependency queue unavailable; exact-file review guards retained." else null) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _health.update { it.copy(scanError = "Mod health scan unavailable. Check storage access and retry.") }
            } finally {
                _health.update { it.copy(scanning = false) }
            }
        }
    }

    fun scanModConflicts() {
        if (_health.value.scanningConflicts) return
        _health.update { it.copy(scanningConflicts = true, conflicts = null, conflictError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = fileManager.scanConflicts()
                _health.update { it.copy(conflicts = result) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _health.update { it.copy(conflictError = "Conflict inspection unavailable. Check storage and retry.") }
            } finally {
                _health.update { it.copy(scanningConflicts = false) }
            }
        }
    }

    fun saveDependencyQueue(files: List<DependencyFile>, observed: ModHealthReport,
                            incoming: ModArchivePreview?, includeOptional: Boolean) {
        if (_health.value.queueBusy) return
        _health.update { it.copy(queueBusy = true, queueError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                check(!com.sdvsync.BuildConfig.CBNX_LAB) { "Live dependency downloads are unavailable in the isolated lab" }
                val fresh = fileManager.scanHealth()
                check(fresh.complete && observed.complete && fresh.entries == observed.entries) {
                    "Installed inventory changed or is incomplete; rescan and review the dependency plan"
                }
                if (incoming != null) check(_state.value.pendingPreview?.sha256 == incoming.sha256 &&
                    _state.value.pendingPreview?.manifests == incoming.manifests) {
                    "The reviewed archive changed; reopen its dependency plan"
                }
                val plan = ModDependencyPlanner.plan(fresh, incoming?.manifests.orEmpty(), includeOptional)
                check(plan.complete && plan.cycles.isEmpty()) { "Resolve incomplete or circular dependencies first" }
                val choices = files.associateBy { it.uniqueId }
                val saved = plan.ordered.mapNotNull { need ->
                    choices[need.id]?.also { file ->
                        check(need.downloadable && (need.required || includeOptional) &&
                            file.minimumVersions == need.minimumVersions) { "Dependency requirement changed; review again" }
                    }
                }
                check(saved.isNotEmpty() && saved.size == files.size) { "Selected dependencies no longer match this plan" }
                val earlier = hashSetOf<String>()
                for (file in saved) {
                    val missing = plan.unresolvedPrerequisites(file.uniqueId) - earlier
                    check(missing.isEmpty()) {
                        "Resolve or select providers before ${file.uniqueId}: ${missing.take(5).joinToString()}"
                    }
                    earlier.add(file.uniqueId)
                }
                dependencyQueue.save(saved)
                _health.update { it.copy(report = fresh, dependencyFiles = dependencyQueue.active()) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                _health.update { it.copy(queueError = e.message?.take(200) ?: "Cannot save dependency queue") }
            } finally { _health.update { it.copy(queueBusy = false) } }
        }
    }

    fun clearDependencyQueue() {
        if (_health.value.queueBusy) return
        _health.update { it.copy(queueBusy = true, queueError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                dependencyQueue.clear()
                _health.update { it.copy(dependencyFiles = emptyList()) }
            } catch (_: Exception) {
                _health.update { it.copy(queueError = "Cannot clear dependency queue; guards retained.") }
            } finally { _health.update { it.copy(queueBusy = false) } }
        }
    }

    /** Re-observe actual installation before releasing the next exact browser route. */
    suspend fun nextDependencyUrl(expected: DependencyFile): String? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        try {
            check(!com.sdvsync.BuildConfig.CBNX_LAB) { "Live dependency downloads are unavailable in the isolated lab" }
            val fresh = fileManager.scanHealth()
            val queue = dependencyQueue.active()
            _health.update { it.copy(report = fresh, dependencyFiles = queue, queueError = null) }
            check(fresh.complete) { "Repair incomplete inventory before continuing the dependency queue" }
            val next = queue.firstOrNull { !ModDependencyPlanner.isSatisfied(fresh, it.uniqueId, it.minimumVersions) }
            check(next == expected) { "Dependency queue changed; review the next item again" }
            val currentGraph = ModDependencyPlanner.plan(fresh, rootIds = setOf(expected.uniqueId))
            check(currentGraph.complete && currentGraph.cycles.isEmpty() &&
                currentGraph.unresolvedPrerequisites(expected.uniqueId).isEmpty()) {
                "Known prerequisites changed or remain unresolved. Rescan and review the dependency plan."
            }
            check(ModDownloadJournal(context).list().none { it.source == "nexus" && it.modId == expected.modId &&
                it.fileId == expected.fileId && it.status in setOf("QUEUED", "DOWNLOADING", "VALIDATING",
                    "INSTALLING", "REVIEW_REQUIRED", "BLOCKED", "PAUSED", "VERIFY_REQUIRED") }) {
                "This exact file already has a transfer or review; open Downloads first"
            }
            expected.browserUrl
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (e: Exception) {
            _health.update { it.copy(queueError = e.message?.take(200) ?: "Cannot open dependency file") }
            null
        }
    }

    fun analyzeSmapiLog(uri: Uri) {
        if (_health.value.importingLog) return
        _health.update { it.copy(importingLog = true, log = null, logError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val report = requireNotNull(context.contentResolver.openInputStream(uri)) { "Cannot open selected log" }
                    .use(ModHealth::analyzeLog)
                _health.update { it.copy(log = report) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Do not retain URIs, full logs or provider exception text.
                _health.update { it.copy(logError = "Cannot analyze log. Select a UTF-8 SMAPI text log up to 4 MiB.") }
            } finally {
                _health.update { it.copy(importingLog = false) }
            }
        }
    }

    fun clearSmapiLog() {
        if (!_health.value.importingLog) _health.update { it.copy(log = null, logError = null) }
    }

    /** Downloads uses the review state only; local inventory is loaded on local screen entry. */
    fun setLocalInventoryVisible(visible: Boolean) {
        val wasVisible = localInventoryVisible.getAndSet(visible)
        if (visible && !wasVisible) {
            // Verify the selected root/provider before presenting a persistent warm image.
            // The load routine skips the physical pass if the confirmed scope is still fresh.
            loadInstalledMods(forceManifestRead = false, skipFresh = true)
        }
    }

    private fun reconcileInventoryChange(change: ModFileManager.InventoryChange) {
        synchronized(inventoryLock) {
            // StateFlow may conflate commits. Only apply a consecutive, complete delta.
            if (!inventoryLoading && change.revision == inventoryRevision + 1 &&
                inventoryRevision >= 0 && change.installed != null &&
                !_state.value.isLoading && _state.value.error == null) {
                applyInstalledResults(change.installed, change.complete)
                inventoryRevision = change.revision
            }
        }
    }

    private fun ensureLocalInventory() {
        synchronized(inventoryLock) {
            if (localInventoryVisible.get() && !inventoryLoading &&
                inventoryRevision != fileManager.inventoryChanges.value.revision) {
                val cached = fileManager.cachedDisplayInventory()
                if (cached != null && cached.revision == fileManager.inventoryChanges.value.revision) {
                    val newInventory = inventoryRevision < 0
                    _state.update { it.copy(isLoading = false, error = null) }
                    applyInstalledResults(cached.mods, complete = true)
                    inventoryRevision = cached.revision
                    if (newInventory) restoreCachedUpdateMetadata()
                } else loadInstalledMods(forceManifestRead = false)
            }
        }
    }

    fun loadInstalledMods() {
        loadInstalledMods(forceManifestRead = true)
        if (_state.value.rootWorkspace.enabled) refreshPrivateInventory()
    }

    fun rebuildLocalInventory() {
        if (_state.value.inventoryReconciling || _state.value.isApplyingBulkSelection || _state.value.isApplyingReview) return
        viewModelScope.launch(Dispatchers.IO) {
            fileManager.requestInventoryIndexRebuild()
            loadInstalledMods(forceManifestRead = true)
        }
    }

    private fun loadInstalledMods(forceManifestRead: Boolean, skipFresh: Boolean = false, scoped: Boolean = false) {
        val epoch = synchronized(inventoryLock) {
            if (inventoryLoading) return
            inventoryLoading = true
            inventoryEpoch
        }
        val generation = inventoryGeneration.incrementAndGet()
        viewModelScope.launch(Dispatchers.IO) {
            var observedRevision = fileManager.inventoryChanges.value.revision
            if (generation != inventoryGeneration.get()) return@launch
            _state.update { it.copy(inventoryReconciling = true, error = null) }
            try {
                val warm = fileManager.warmDisplayInventory()
                val wasConfirmed = warm != null && !_state.value.isLoading &&
                    _state.value.folderScope == warm.scope && _state.value.installedMods == warm.mods &&
                    synchronized(inventoryLock) { inventoryRevision >= 0 }
                if (generation != inventoryGeneration.get()) return@launch
                if (warm != null) {
                    val folderChanged = _state.value.folderScope != warm.scope || _state.value.physicalCategories != warm.categories
                    _state.update { it.copy(isLoading = false, error = null).withFolderInventory(warm.scope, warm.categories) }
                    if (_state.value.installedMods != warm.mods || folderChanged) applyInstalledResults(warm.mods, complete = true, warm = warm)
                    if (skipFresh && fileManager.cachedDisplayInventory() != null && !fileManager.needsInventoryReconciliation()) {
                        observedRevision = fileManager.inventoryChanges.value.revision
                        _state.update { it.copy(inventoryReconciling = false) }
                        if (!wasConfirmed) {
                            loadProfiles()
                            refreshCachedUpdateMetadata(warm.mods, generation)
                        }
                        return@launch
                    }
                } else _state.update { it.copy(isLoading = true, installedMods = emptyList(), displayedMods = emptyList(),
                    folderProjection = LocalFolderProjection()).withFolderInventory(null, emptySet()) }
                val priorSelection = if (warm != null) try { dataStore.profileSelection.first() }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (failure: Exception) { AppLogger.e(TAG, "Profile metadata unavailable for reconciliation", failure); null }
                else null
                val (mods, revision) = synchronized(fileManager) {
                    (if (forceManifestRead) fileManager.listInstalledModsForDisplay()
                    else fileManager.listInstalledModsForDisplay(forceManifestRead = false, scoped = scoped)) to fileManager.inventoryChanges.value.revision
                }
                observedRevision = revision
                if (generation != inventoryGeneration.get()) return@launch
                // A periodic metadata observation that confirms the current rows should
                // not rebuild the projection, recalculate compatibility, or reload profiles.
                if (!forceManifestRead && wasConfirmed && warm != null && warm.mods == mods &&
                    warm.scope == fileManager.verifiedInventoryScope() &&
                    warm.categories == fileManager.cachedDisplayInventory()?.categories) {
                    _state.update { it.copy(inventoryReconciling = false) }
                    return@launch
                }
                // Only observed changes within the same verified scope may update the active
                // profile. The DataStore CAS refuses pending/concurrent logical edits.
                if (warm != null && priorSelection != null && warm.scope == fileManager.verifiedInventoryScope() &&
                    !_state.value.membershipApplying && !_state.value.isApplyingBulkSelection) {
                    workspaceProfileLock.withLock {
                        if (revision == fileManager.inventoryChanges.value.revision) {
                            try { dataStore.reconcileExternalInventory(priorSelection, warm.mods, mods) }
                            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                            catch (error: Exception) {
                                AppLogger.e(TAG, "External membership reconciliation refused", error)
                                _state.update { it.copy(profileMessage = "External mod changes observed; profile reconciliation refused") }
                            }
                        }
                    }
                }
                // Publish local inventory before reading optional update metadata.
                _state.update {
                    val versions = mods.map { mod -> ModSelectionPolicy.normalized(mod.manifest.uniqueID) to mod.manifest.version }.toSet()
                    fun current(updates: Map<String, ModUpdateInfo>) = updates.filterValues { update ->
                        (ModSelectionPolicy.normalized(update.uniqueID) to update.installedVersion) in versions
                    }
                    if (generation != inventoryGeneration.get()) it else it.copy(projectionPending = true, installedMods = mods, updates = current(it.updates), rawUpdates = current(it.rawUpdates),
                        ignoredUpdates = current(it.ignoredUpdates), selectedModIds = LocalSelectionIdentity.retain(it.selectedModIds, it.installedMods, mods),
                        bulkPreview = null, isLoading = false, inventoryReconciling = false, compatibilityIssues = ModCompatibility.audit(mods))
                        .withFolderInventory(fileManager.verifiedInventoryScope(), fileManager.cachedDisplayInventory()?.categories.orEmpty())
                }
                updateDisplayedMods()
                loadProfiles()
                refreshCachedUpdateMetadata(mods, generation)

                // Local inventory refresh deliberately never performs an online update check.
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) {
                AppLogger.e(TAG, "Failed to load mods", e)
                // A failed read invalidates the shared snapshot. Acknowledge that revision
                // instead of retrying endlessly until the storage problem is resolved.
                observedRevision = fileManager.inventoryChanges.value.revision
                _state.update {
                    if (generation == inventoryGeneration.get()) it.copy(isLoading = false,
                        error = e.message ?: "Failed to load mods", inventoryReconciling = false, installedMods = emptyList(),
                        displayedMods = emptyList(), folderProjection = LocalFolderProjection(), physicalCategories = emptySet(), folderScope = null,
                        projectionPending = false, updates = emptyMap(), rawUpdates = emptyMap(),
                        ignoredUpdates = emptyMap(), compatibilityIssues = emptyList(),
                        selectedModIds = emptySet(), selectionMode = false, expandedLocalRows = emptySet(), bulkPreview = null) else it
                }
            } finally {
                _state.update { if (generation == inventoryGeneration.get()) it.copy(inventoryReconciling = false) else it }
                synchronized(inventoryLock) {
                    inventoryRevision = if (epoch == inventoryEpoch) observedRevision else -1L
                    inventoryLoading = false
                }
                // Consume a single concurrent install delta rather than rewalking the library.
                reconcileInventoryChange(fileManager.inventoryChanges.value)
                ensureLocalInventory()
            }
        }
    }

    /** Also used when a new ViewModel restores the in-memory rows. No network or storage scan. */
    private suspend fun refreshCachedUpdateMetadata(mods: List<InstalledMod>, generation: Long) {
        try {
            val versions = mods.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) to it.manifest.version }.toSet()
            val rawUpdates = dataStore.getUpdateCache().filterValues { update ->
                (ModSelectionPolicy.normalized(update.uniqueID) to update.installedVersion) in versions
            }
            val observations = dataStore.getUpdateObservations()
            val lastSuccess = dataStore.getLastUpdateCheck()
            val ignored = dataStore.ignoredUpdateVersions()
            _state.update {
                if (generation != inventoryGeneration.get() || it.installedMods != mods || it.isCheckingUpdates) it else it.copy(
                    projectionPending = true, rawUpdates = rawUpdates, updates = ModUpdatePolicy.actionable(rawUpdates, ignored),
                    updateObservations = observations, lastUpdateCheckMs = lastSuccess,
                    ignoredUpdates = ModUpdatePolicy.ignored(rawUpdates, ignored), updateError = null)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) {
            _state.update { if (generation == inventoryGeneration.get()) it.copy(updateError = "Cached update metadata unavailable") else it }
        }
        if (generation == inventoryGeneration.get()) updateDisplayedMods()
    }

    private fun restoreCachedUpdateMetadata() {
        val mods = _state.value.installedMods
        val generation = inventoryGeneration.get()
        viewModelScope.launch(Dispatchers.IO) { refreshCachedUpdateMetadata(mods, generation) }
    }

    fun checkForUpdates() {
        if (_state.value.isCheckingUpdates) return
        _state.update { it.copy(isCheckingUpdates = true, updateError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Fresh manifest boundaries, including disabled mods; no full asset walk.
                val observed = fileManager.observeInstalledModsForUpdate()
                val result = updateChecker.checkDetailed(observed, updateContext = fileManager.updateRuntimeContext())
                val updates = result.updates

                // A successful check is the only path permitted to replace cache.
                dataStore.setUpdateSnapshot(result)
                val ignored = dataStore.ignoredUpdateVersions()
                _state.update { state ->
                    val current = updates.filterValues { update -> state.installedMods.any { mod ->
                        mod.manifest.uniqueID.equals(update.uniqueID, true) && mod.manifest.version == update.installedVersion
                    } }
                    state.copy(
                    rawUpdates = current,
                    updateObservations = result.observations,
                    lastUpdateCheckMs = result.checkedAtMs,
                    projectionPending = true, updates = ModUpdatePolicy.actionable(current, ignored),
                    ignoredUpdates = ModUpdatePolicy.ignored(current, ignored),
                    updateError = null, isCheckingUpdates = false) }
                updateDisplayedMods()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                _state.update { it.copy(isCheckingUpdates = false) }; throw cancelled
            } catch (e: Exception) {
                AppLogger.w(TAG, "Update check unavailable; previous cache retained")
                _state.update { it.copy(isCheckingUpdates = false,
                    updateError = if (e is com.sdvsync.mods.api.SmapiRuntimeUnavailable) e.message
                        else "Update status unavailable; previous results retained") }
            }
        }
    }

    fun toggleIgnoredUpdates() {
        _state.update { it.copy(showIgnoredUpdates = !it.showIgnoredUpdates) }
    }

    fun ignoreUpdate(uniqueID: String) = changeIgnoredVersion(uniqueID, ignore = true)
    fun unignoreUpdate(uniqueID: String) = changeIgnoredVersion(uniqueID, ignore = false)

    private fun changeIgnoredVersion(uniqueID: String, ignore: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val id = ModUpdatePolicy.normalizedId(uniqueID)
                val raw = _state.value.rawUpdates.values.firstOrNull {
                    ModUpdatePolicy.normalizedId(it.uniqueID) == id
                } ?: return@launch
                dataStore.setIgnoredUpdateVersion(id, if (ignore) raw.latestVersion else null)
                val ignored = dataStore.ignoredUpdateVersions()
                _state.update { it.copy(
                    projectionPending = true, updates = ModUpdatePolicy.actionable(it.rawUpdates, ignored),
                    ignoredUpdates = ModUpdatePolicy.ignored(it.rawUpdates, ignored)) }
                updateDisplayedMods()
            } catch (e: Exception) {
                _state.update { it.copy(updateError = "Update preference not changed") }
            }
        }
    }

    // A backup is an explicit command; removal is authorized only by the simple delete dialog.
    fun reviewLocalModAction(mod: InstalledMod, backup: Boolean) {
        if (_state.value.localModAction != null || _state.value.profileRecoveryPending) return
        if (backup) executeLocalModAction(LocalModAction(mod, true))
        else _state.update { it.copy(localModAction = LocalModAction(mod, false, busy = false)) }
    }

    fun dismissLocalModAction() {
        _state.update { if (it.localModAction?.busy == true) it else it.copy(localModAction = null) }
    }

    fun confirmLocalModAction(stopped: Boolean) {
        val action = _state.value.localModAction ?: return
        if (!stopped || action.busy || action.backup || _state.value.profileRecoveryPending) return
        executeLocalModAction(action)
    }

    private fun executeLocalModAction(action: LocalModAction) {
        _state.update { it.copy(localModAction = action.copy(busy = true), profileMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                fileManager.requireDirectMutationAllowed()
                val review = fileManager.previewRemoval(action.mod.folderName, action.mod.manifest.uniqueID)
                check(review.version == action.mod.manifest.version) { "Mod changed; refresh the library" }
                val message = if (action.backup) {
                    val snapshot = fileManager.createReviewedSnapshot(review, true)
                    "Backup retained: ${snapshot.id.take(8)}"
                } else {
                    fileManager.requireDirectMutationAllowed()
                    check(fileManager.removeReviewed(review, true))
                    runCatching { dataStore.removeModMetadata(review.uniqueId) }
                    "Mod removed; verified backup retained"
                }
                _state.update { it.copy(profileMessage = message) }
                refreshRetainedSnapshots()
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) {
                _state.update { it.copy(profileMessage = reviewProblem(error)) }
            } finally { _state.update { it.copy(localModAction = null) } }
        }
    }

    fun refreshRetainedSnapshots() {
        if (_state.value.isLoadingSnapshots) return
        _state.update { it.copy(isLoadingSnapshots = true, snapshotError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val snapshots = fileManager.listRetainedSnapshots()
                _state.update { it.copy(snapshots = snapshots) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (error: Exception) {
                _state.update { it.copy(snapshotError = "Snapshots unavailable: ${reviewProblem(error)}") }
            } finally {
                _state.update { it.copy(isLoadingSnapshots = false) }
            }
        }
    }

    internal fun deferPendingReview(expected: ModReviewQueue.Receipt) {
        if (_state.value.isApplyingReview || _state.value.isPreparingReview || !reviewAction.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try { pending.deferHead(expected) }
            catch (error: Exception) { _state.update { it.copy(importMessage = error.message ?: "Cannot defer archive") } }
            finally { reviewAction.set(false); refreshSafetyState() }
        }
    }

    fun refreshSafetyState() = prepareReview()

    fun openPendingReview() = prepareReview(announceEmpty = true)

    fun installPendingArchive() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val receipt = pending.headReceipt() ?: error("No archive ready to install")
                installPendingArchive(receipt)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) { _state.update { it.copy(importMessage = reviewProblem(e)) } }
        }
    }

    internal fun installPendingArchive(receipt: ModReviewQueue.Receipt) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Explicit clicks authorize only the exact receipt; batch ASK and legacy
                // unverified ZIPs retain their explicit review workflow.
                if (receipt.importKey != null) {
                    prepareReview(announceEmpty = true, expectedReceipt = receipt)
                    return@launch
                }
                val scope = fileManager.workspaceDeploymentScope()
                if (scope == null || batchMembership(receipt) != null ||
                    !Regex("[a-f0-9]{64}").matches(receipt.sha256)) {
                    prepareReview(announceEmpty = true, installRequested = true, expectedReceipt = receipt)
                    return@launch
                }
                val authorized = pending.withReceipt(receipt) {
                    if (receipt.jobId.isNotBlank()) check(ModDownloadJournal(context).list().any {
                        it.id == receipt.jobId && it.source == receipt.source && it.modId == receipt.modId &&
                            it.fileId == receipt.fileId && it.status in setOf("REVIEW_REQUIRED", "BLOCKED")
                    }) { "Archive outcome is uncertain; inspect operation history first" }
                    // Never redirect an already authorized receipt onto another root.
                    check(receipt.autoScope == null || receipt.autoScope == scope) { "Restore original Mods storage first" }
                    pending.authorizeInstall(receipt, scope)
                }
                resumeRequestedArchive(expected = authorized)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) { _state.update { it.copy(importMessage = reviewProblem(e)) } }
        }
    }

    /** Retry only deliberately authorized receipts, never legacy/manual or uncertain receipts.
     * A blocked head does not prevent a separately authorized dependency in the backlog.
     * Metadata and queue advancement follow the same lock ordering as manual review.
     */
    private suspend fun resumeRequestedArchive(expected: ModReviewQueue.Receipt? = null) {
        if (_state.value.isPreparingReview || !reviewAction.compareAndSet(false, true)) return
        var refresh = false
        try {
            val candidates = pending.automaticReceipts()
            autoAttempts.keys.retainAll(candidates.toSet())
            if (candidates.isEmpty()) return
            val revision = fileManager.inventoryChanges.value.revision
            val now = android.os.SystemClock.elapsedRealtime()
            val journal = ModDownloadJournal(context)
            val records = journal.list()
            val receipt = candidates.firstOrNull { candidate ->
                (expected == null || expected == candidate) &&
                    (candidate.source == "local" || candidate.explicitInstall || !ModDownloadPreferences.requiresApproval(context)) &&
                    (candidate.jobId.isBlank() || records.any {
                        it.id == candidate.jobId && it.source == candidate.source &&
                            it.modId == candidate.modId && it.fileId == candidate.fileId &&
                            it.status in setOf("REVIEW_REQUIRED", "BLOCKED")
                    }) && (expected != null || autoAttempts[candidate]?.let {
                        it.first != revision || now - it.second >= 60_000
                    } != false)
            } ?: return
            val scope = requireNotNull(receipt.autoScope)
            // Scope and positive process observation are inexpensive compared with extraction.
            if (fileManager.workspaceDeploymentScope() != scope) {
                autoAttempts[receipt] = revision to now
                return
            }
            try { fileManager.requireDirectMutationAllowed() }
            catch (e: IllegalStateException) {
                if (expected != null) _state.update { it.copy(importMessage = "Game running; archive queued until closed.") }
                return
            }
            val profile = dataStore.profileSelection.first()
            if (profile.pending || profile.deployment != null) return
            autoAttempts[receipt] = revision to now
            reviewGeneration.incrementAndGet()
            _state.update { it.copy(isApplyingReview = true, isPreparingReview = false) }
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.MOD_INSTALL)
            try {
                val result = pending.withAutomaticReceipt(receipt) { archive ->
                    check(Regex("[a-f0-9]{64}").matches(receipt.sha256)) { "Missing automatic archive checksum" }
                    val outcome = fileManager.installRequestedArchive(archive, receipt.source, receipt.modId,
                        receipt.fileId, scope, receipt.sha256,
                        mode = ModReplacementChoices.mode(receipt.jobId) ?: ModReplacementMode.CLEAN_REPLACE) {
                        check(receipt.source == "local" || receipt.explicitInstall || !ModDownloadPreferences.requiresApproval(context)) {
                            "Download-only preference enabled"
                        }
                        try { kotlinx.coroutines.runBlocking { fileManager.requireDirectMutationAllowed() } }
                        catch (_: IllegalStateException) { throw ArchiveGameDeferred() }
                        val currentProfile = kotlinx.coroutines.runBlocking { dataStore.profileSelection.first() }
                        if (currentProfile.pending || currentProfile.deployment != null) throw ArchiveProfileDeferred()
                        // Consume durable automatic permission before the first live write.
                        pending.disableAuto(receipt)
                        if (receipt.jobId.isNotBlank()) check(journal.beginRequestedInstall(receipt)) {
                            "Archive journal cannot authorize installation"
                        }
                    }
                    when (outcome) {
                        is RequestedArchiveOutcome.Installed -> {
                            if (receipt.jobId.isNotBlank()) check(journal.update(receipt.jobId, "INSTALLED",
                                detail = "Automatically installed staged archive; snapshots retained")) {
                                "Installation requires manual reconciliation"
                            }
                            pending.clearAutomatic(receipt)
                            ModReplacementChoices.forget(receipt.jobId)
                        }
                        is RequestedArchiveOutcome.Deferred -> {
                            if (!outcome.retryable && receipt in pending.automaticReceipts()) pending.disableAuto(receipt)
                            if (receipt.jobId.isNotBlank()) journal.update(receipt.jobId, "REVIEW_REQUIRED",
                                detail = outcome.message)
                        }
                        is RequestedArchiveOutcome.Uncertain -> {
                            if (receipt.jobId.isNotBlank()) journal.update(receipt.jobId, "VERIFY_REQUIRED",
                                detail = "Outcome uncertain; inspect Mods before retry")
                        }
                    }
                    outcome
                }
                when (result) {
                    is RequestedArchiveOutcome.Installed -> {
                        try {
                            dataStore.recordInstalledProfileMods(result.mods)
                            if (receipt.source != "local") result.mods.forEach { mod ->
                                dataStore.setModMetadata(mod.manifest.uniqueID, com.sdvsync.mods.ModMetadata(
                                    installedFrom = "${receipt.source}:${receipt.modId}", installedAt = System.currentTimeMillis()))
                            }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (e: Exception) { AppLogger.e(TAG, "Install succeeded, metadata update failed", e) }
                        _state.update { it.copy(pendingReceiptReady = false, pendingPreview = null,
                            pendingReplacement = null, importMessage = "Installed: ${result.mods.joinToString { m -> m.manifest.name }}") }
                        refresh = true
                    }
                    is RequestedArchiveOutcome.Deferred -> {
                        if (result.enablePrerequisites.isNotEmpty()) try {
                            dataStore.stageDeployment(scope, requests = result.enablePrerequisites.associateWith { true },
                                mods = result.inventory, archivePrerequisites = true)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (e: Exception) { AppLogger.e(TAG, "Prerequisite deployment deferred", e) }
                        _state.update { it.copy(importMessage = result.message) }
                        refresh = expected != null || !result.retryable
                    }
                    is RequestedArchiveOutcome.Uncertain -> {
                        _state.update { it.copy(importMessage = "Installation needs verification: ${result.message}") }
                        refresh = true
                    }
                }
            } finally { activity.close() }
        } finally {
            _state.update { it.copy(isApplyingReview = false) }
            reviewAction.set(false)
            if (refresh) refreshSafetyState()
        }
    }

    fun chooseReplacementMode(mode: ModReplacementMode, applyToBatch: Boolean) =
        prepareReview(mode = mode, applyToBatch = applyToBatch, explicit = true)

    fun chooseInstallCategory(category: String) = prepareReview(category = category.trim(), explicit = true)

    fun chooseBatchPolicy(edit: Edit, key: String?, value: String?) =
        prepareReview(explicit = true, policyEdit = Triple(edit, key, value))

    private fun batchMembership(receipt: ModReviewQueue.Receipt): UserscriptInstallPolicyStore.Membership? =
        if (receipt.source == "nexus" && receipt.jobId.isNotBlank() && receipt.batchManaged != false)
            batchPolicies.find(receipt.jobId, receipt.modId, receipt.fileId).also {
                check(receipt.batchManaged != true || it != null) { "Registered batch identity unavailable." }
            } else null

    private fun reviewProblem(error: Throwable?): String =
        error?.message?.replace(Regex("[\\r\\n]+"), " ")?.take(260)?.takeIf { it.isNotBlank() }
            ?: "Archive or destination could not be inspected."

    private fun publishReview(generation: Long, receipt: ModReviewQueue.Receipt,
                              transform: (ModManagerState) -> ModManagerState) {
        pending.withReceipt(receipt) {
            _state.update { if (generation == reviewGeneration.get() && !reviewAction.get()) transform(it) else it }
        }
    }

    suspend fun freshUpdateInventory() = kotlinx.coroutines.withContext(Dispatchers.IO) {
        fileManager.observeInstalledModsForUpdate()
    }

    suspend fun freshUpdateInventorySnapshot() = kotlinx.coroutines.withContext(Dispatchers.IO) {
        fileManager.observeUpdateInventorySnapshot()
    }

    suspend fun updateStorageBinding() = kotlinx.coroutines.withContext(Dispatchers.IO) {
        fileManager.observeUpdateStorageBinding()
    }

    private fun verifyDependencyFile(receipt: ModReviewQueue.Receipt, preview: ModArchivePreview,
                                     verifyUpdate: Boolean = true) {
        val updateStore = AdvancedUpdateStore(context)
        if (verifyUpdate && updateStore.requiresReview(receipt.source, receipt.modId, receipt.fileId)) {
            updateStore.verify(fileManager.observeInstalledModsForInstallReview(preview.manifests.map { it.uniqueID }.toSet(), preview.storageProvider),
                receipt.source, receipt.modId, receipt.fileId, preview)
        }
        val expected = dependencyQueue.expected(receipt.source, receipt.modId, receipt.fileId) ?: return
        check(expected.matches(preview.manifests)) {
            val found = preview.manifests.take(4).joinToString { "${it.uniqueID} v${it.version}" }.take(120)
            "Dependency mismatch: expected ${expected.uniqueId} ≥ ${expected.minimumVersions.joinToString().ifBlank { "any" }}; found $found"
        }
    }

    private fun prepareBatchReview(receipt: ModReviewQueue.Receipt, member: UserscriptInstallPolicyStore.Membership,
                                   generation: Long, edit: Triple<Edit, String?, String?>?, expectedRevision: String?) {
        val stored = batchPolicies.read(member, receipt.sha256)
        check(edit == null || stored.revision == expectedRevision) { "Batch policy changed; reopen the review" }
        val proposed = if (edit == null) stored else stored.edit(edit.first, edit.second, edit.third)
        val selected = proposed.effectiveMode().takeUnless { it == "ASK" }?.let { ModReplacementMode.valueOf(it) }
        val overrides = proposed.modModes.mapValues { ModReplacementMode.valueOf(it.value) }
        val destination = proposed.effectiveCategory()
        val zip = pending.archiveForReview(receipt)
        val attempt = zip?.let {
            runCatching {
                fileManager.previewFromZip(it, selected ?: ModReplacementMode.CLEAN_REPLACE, destination, overrides).also { preview ->
                    check(preview.sha256 == receipt.sha256) { "Archive checksum changed during review; refresh." }
                    verifyDependencyFile(receipt, preview)
                }
            }
        }
        val safe = attempt?.getOrNull()?.sha256 == receipt.sha256
        // A provisional clean/root preview is never installation authority if the policy failed.
        val preview = if (safe) attempt?.getOrNull()
            else if (selected == ModReplacementMode.MERGE_FILES || destination.isNotEmpty() || overrides.isNotEmpty()) zip?.let { runCatching { fileManager.previewFromZip(it) }.getOrNull()?.takeIf { preview ->
                receipt.sha256.isBlank() || preview.sha256 == receipt.sha256
            } } else null
        if (generation != reviewGeneration.get()) return
        check(receipt == pending.receipt()) { "Review head changed; reopen the archive" }
        val policy = if (edit != null && safe) pending.withReceipt(receipt) {
            check(generation == reviewGeneration.get()) { "Review changed before saving policy" }
            batchPolicies.commit(proposed)
        } else stored
        if (generation != reviewGeneration.get()) return
        check(receipt == pending.receipt()) { "Review head changed; reopen the archive" }
        publishReview(generation, receipt) { it.copy(hasPendingReview = true,
            pendingPreview = preview, pendingLabel = receipt.name, pendingModId = receipt.modId,
            pendingFileId = receipt.fileId, pendingDigest = receipt.sha256, pendingJobId = receipt.jobId,
            pendingBatchPolicy = policy, pendingPolicyReady = safe,
            pendingReplacement = selected.takeIf { safe && preview?.requiresReplacement == true },
            pendingCategory = if (safe) preview?.category.orEmpty() else policy.effectiveCategory(),
            snapshots = runCatching { fileManager.listRetainedSnapshots() }.getOrDefault(it.snapshots),
            pendingReviewError = if (safe) null else if (zip == null) "Archive missing or checksum mismatch."
                else reviewProblem(attempt?.exceptionOrNull()),
            importMessage = if (edit != null && safe) "Batch policy saved. Review the resulting actions before installing."
                else it.importMessage) }
    }

    private fun prepareReview(mode: ModReplacementMode? = null, category: String? = null,
                              applyToBatch: Boolean = false, explicit: Boolean = false,
                              policyEdit: Triple<Edit, String?, String?>? = null, announceEmpty: Boolean = false, installRequested: Boolean = false, expectedReceipt: ModReviewQueue.Receipt? = null) {
        if (reviewAction.get()) return
        val generation = reviewGeneration.incrementAndGet()
        val previous = _state.value
        _state.update { it.copy(isPreparingReview = true) }
        viewModelScope.launch(Dispatchers.IO) {
            var captured: ModReviewQueue.Receipt? = null
            try {
                if (installRequested) fileManager.requireDirectMutationAllowed()
                val receipt = pending.headReceipt()
                if (receipt == null) {
                    val hasPending = pending.hasPending()
                    _state.update { if (generation == reviewGeneration.get()) it.copy(
                        hasPendingReview = hasPending, pendingReceiptReady = false,
                        importMessage = if (announceEmpty && !hasPending) "No archive awaiting review" else it.importMessage,
                        pendingPreview = null, pendingReplacement = null, pendingBatchPolicy = null,
                        pendingPolicyReady = false, pendingLabel = "", pendingJobId = "",
                        pendingDigest = "", pendingModId = "", pendingFileId = "", pendingSource = "",
                        pendingBatchManaged = null, pendingQueueId = null,
                        pendingReviewError = if (hasPending) "Review receipt is missing; the archive needs recovery." else null
                    ) else it }
                    return@launch
                }
                check(expectedReceipt == null || receipt == expectedReceipt) { "Archive changed; select it again" }
                captured = receipt
                val same = previous.matchesReceipt(receipt)
                // Publish receipt before policy lookup, ZIP hashing, recovery or inventory traversal.
                // A failed preview must never leave the discard button bound to another archive.
                publishReview(generation, receipt) { it.copy(
                    hasPendingReview = true, pendingReceiptReady = true,
                    pendingLabel = receipt.name, pendingModId = receipt.modId,
                    pendingFileId = receipt.fileId, pendingDigest = receipt.sha256,
                    pendingJobId = receipt.jobId, pendingSource = receipt.source,
                    pendingBatchManaged = receipt.batchManaged, pendingQueueId = receipt.queueId,
                    pendingPreview = if (same) it.pendingPreview else null,
                    pendingReplacement = if (same) it.pendingReplacement else null,
                    pendingCategory = if (same) it.pendingCategory else "",
                    pendingBatchPolicy = if (same) it.pendingBatchPolicy else null,
                    pendingPolicyReady = false, pendingReviewError = null)
                }
                check(!explicit || same) { "Review head changed; inspect the current archive." }
                val membership = batchMembership(receipt)
                if (membership != null) {
                    if (explicit) check(previous.pendingBatchPolicy?.let {
                        it.membership.batchId == membership.batchId && it.membership.jobId == membership.jobId
                    } == true) { "Batch review changed" }
                    val edit = policyEdit ?: when {
                        mode != null -> Triple(if (applyToBatch) Edit.DEFAULT_MODE else Edit.ARCHIVE_MODE, null, mode.name)
                        category != null -> Triple(Edit.ARCHIVE_CATEGORY, null, category)
                        else -> null
                    }
                    prepareBatchReview(receipt, membership, generation, edit, previous.pendingBatchPolicy?.revision)
                    return@launch
                }
                check(policyEdit == null && (!explicit || previous.pendingBatchPolicy == null)) { "Batch membership changed" }
                val interruptedInstall = pending.localInstallStarted(receipt)
                val decision = pending.localDecision(receipt)
                val selected = mode ?: decision?.mode ?: (if (same) previous.pendingReplacement else null)
                    ?: ModReplacementChoices.mode(receipt.jobId)
                val destination = category ?: decision?.category ?: if (same) previous.pendingCategory else ""
                val zip = pending.archiveForReview(receipt)
                val attempt = zip?.let {
                    runCatching {
                        fileManager.previewFromZip(it, selected ?: ModReplacementMode.CLEAN_REPLACE, destination,
                            checkImportDependencies = receipt.importKey != null).also { preview ->
                            check(receipt.sha256.isBlank() || preview.sha256 == receipt.sha256) { "Archive checksum changed during review; refresh." }
                            verifyDependencyFile(receipt, preview)
                        }
                    }
                }
                // Keep a usable clean/root preview if the selected merge or category is unsafe.
                val fallback = attempt?.isFailure == true && (selected == ModReplacementMode.MERGE_FILES || destination.isNotEmpty())
                val review = if (fallback) zip?.let {
                    runCatching { fileManager.previewFromZip(it, checkImportDependencies = receipt.importKey != null) }.getOrNull()?.takeIf { preview ->
                        receipt.sha256.isBlank() || preview.sha256 == receipt.sha256
                    }
                } else attempt?.getOrNull()
                if (generation != reviewGeneration.get()) return@launch
                check(receipt == pending.receipt()) { "Review head changed; reopen the archive" }
                if (interruptedInstall) {
                    check(review != null && !fallback && pending.recoverLocalInstall(receipt, review.approvalKey)) {
                        "An interrupted installation changed the original files. Inspect installed Mods before discarding this receipt."
                    }
                }
                if (receipt.importKey != null && explicit && review != null && !fallback) {
                    pending.withReceipt(receipt) {
                        check(generation == reviewGeneration.get()) { "Review changed before saving choices" }
                        pending.saveLocalDecision(receipt, selected, review.category)
                    }
                }
                if (mode != null && review != null && !fallback && review.requiresReplacement && receipt.importKey == null) {
                    val jobs = ModDownloadJournal(context).list().filter {
                        it.status in setOf("QUEUED", "DOWNLOADING", "VALIDATING", "PAUSED", "REVIEW_REQUIRED", "BLOCKED")
                    }.map { it.id }.toSet()
                    val incoming = NxmAdmissionRuntime.recoveryState.value.rows.filter {
                        it.phase in setOf(NxmRecoveryPolicy.Phase.WAITING, NxmRecoveryPolicy.Phase.DISPATCHING)
                    }.map { it.id }
                    ModReplacementChoices.select(receipt.jobId, jobs + incoming, mode, applyToBatch)
                }
                publishReview(generation, receipt) { it.copy(hasPendingReview = true,
                    pendingPreview = review, pendingLabel = receipt.name,
                    pendingModId = receipt.modId, pendingFileId = receipt.fileId,
                    pendingDigest = receipt.sha256, pendingJobId = receipt.jobId,
                    pendingReplacement = selected.takeIf { !fallback && review?.requiresReplacement == true },
                    pendingCategory = review?.category.orEmpty(),
                    pendingBatchPolicy = null, pendingPolicyReady = !fallback && review != null,
                    pendingReviewError = if (zip == null) "Archive missing or checksum mismatch."
                        else if (fallback || review == null) reviewProblem(attempt?.exceptionOrNull()) else review.dependencyBlock,
                    snapshots = runCatching { fileManager.listRetainedSnapshots() }.getOrDefault(it.snapshots)) }
            } catch (e: Exception) {
                AppLogger.e(TAG, "Unable to prepare archive review", e)
                _state.update {
                    if (generation == reviewGeneration.get() && !reviewAction.get())
                        it.copy(pendingPreview = null, pendingReplacement = null,
                            pendingBatchPolicy = null, pendingPolicyReady = false,
                            pendingReceiptReady = captured?.let { receipt -> it.matchesReceipt(receipt) } == true,
                            pendingReviewError = reviewProblem(e),
                            importMessage = if (installRequested) reviewProblem(e) else it.importMessage)
                    else it
                }
            } finally {
                _state.update { if (generation == reviewGeneration.get()) it.copy(isPreparingReview = false) else it }
                val ready = _state.value
                if (installRequested && generation == reviewGeneration.get() &&
                    captured?.let { ready.matchesReceipt(it) } == true) {
                    if (ready.canInstallReviewed) confirmPendingReview(ready, stopped = true)
                    else _state.update { it.copy(importMessage = ready.pendingReviewError
                        ?: "Choose a replacement option or resolve the archive conflict.") }
                }
            }
        }
    }

    fun importFromUri(uri: Uri) = importFromUris(listOf(uri))

    fun importFromUris(uris: List<Uri>, reviewOnly: Boolean = false) {
        // File-picker imports are durable too; local archives always need explicit review.
        if (reviewOnly) importSharedArchives(uris) else importPersistentArchives(uris)
    }
    fun importFromFolder(uri: Uri) = importPersistentArchives(listOf(uri), folder = true)

    private fun applyInstalledResults(installed: List<InstalledMod>, complete: Boolean = false, warm: ModFileManager.WarmInventory? = null) {
        if (_state.value.isLoading || _state.value.error != null) return
        val folders = installed.map { it.folderName }.toSet()
        _state.update { state ->
            val mods = (if (complete) installed else state.installedMods.filterNot { it.folderName in folders } + installed)
                .sortedBy { it.manifest.name.lowercase(java.util.Locale.ROOT) }
            val versions = mods.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) to it.manifest.version }.toSet()
            fun current(updates: Map<String, ModUpdateInfo>) = updates.filterValues { update ->
                (ModSelectionPolicy.normalized(update.uniqueID) to update.installedVersion) in versions
            }
            state.copy(projectionPending = true, installedMods = mods, updates = current(state.updates),
                rawUpdates = current(state.rawUpdates), ignoredUpdates = current(state.ignoredUpdates),
                selectedModIds = LocalSelectionIdentity.retain(state.selectedModIds, state.installedMods, mods),
                bulkPreview = null, compatibilityIssues = ModCompatibility.audit(mods))
                .withFolderInventory(warm?.scope ?: fileManager.verifiedInventoryScope(),
                    warm?.categories ?: fileManager.cachedDisplayInventory()?.categories.orEmpty())
        }
        updateDisplayedMods()
    }

    fun confirmPendingReview(reviewedState: ModManagerState = _state.value, stopped: Boolean = false) {
        if (reviewedState.pendingPreview?.storageProvider != "DIRECT" && !stopped) return
        if (!reviewedState.canInstallReviewed || !reviewAction.compareAndSet(false, true)) return
        reviewGeneration.incrementAndGet()
        _state.update { it.copy(isApplyingReview = true, isPreparingReview = false) }
        viewModelScope.launch(Dispatchers.IO) {
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.MOD_INSTALL)
            try {
                try {
                    fileManager.requireDirectMutationAllowed()
                    check(!reviewedState.isPreparingReview) { "Review is still preparing" }
                    val reviewReceipt = requireNotNull(pending.headReceipt()) { "Review receipt is missing" }
                    check(reviewedState.matchesReceipt(reviewReceipt)) {
                        "Review head changed; reopen it"
                    }
                    // Keep the exact receipt, filesystem install and durable journal transition
                    // in the synchronous queue lock. DataStore writes suspend, so perform them
                    // only after the committed receipt has been cleared and the lock released.
                    val installedResult = pending.withReceipt(reviewReceipt) {
                        if (reviewReceipt.jobId.isNotBlank()) {
                            val record = ModDownloadJournal(context).list().firstOrNull { it.id == reviewReceipt.jobId }
                            check(record != null && record.source == reviewReceipt.source &&
                                record.modId == reviewReceipt.modId && record.fileId == reviewReceipt.fileId &&
                                record.status in setOf("REVIEW_REQUIRED", "BLOCKED")) {
                                "Review outcome is uncertain; inspect Mods and operation history first"
                            }
                        }
                        val archive = requireNotNull(pending.archiveForReview(reviewReceipt)) { "No pending mod" }
                        val prior = requireNotNull(reviewedState.pendingPreview) { "Cannot approve an invalid archive" }
                        // Exact update bindings are verified once under withVerified below.
                        verifyDependencyFile(reviewReceipt, prior, verifyUpdate = false)
                        check(reviewReceipt.sha256.isBlank() || prior.sha256 == reviewReceipt.sha256) { "Archive checksum changed" }
                        check(reviewedState.pendingPolicyReady && prior.replacementChoicesComplete(reviewedState.pendingReplacement)) {
                            "Choose how to replace every installed mod and review the destination"
                        }
                        val member = batchMembership(reviewReceipt)
                        val approvedPolicy = reviewedState.pendingBatchPolicy
                        if (member != null) {
                            val currentPolicy = batchPolicies.read(member, reviewReceipt.sha256)
                            check(approvedPolicy != null && approvedPolicy.membership.batchId == member.batchId &&
                                approvedPolicy.membership.jobId == member.jobId && approvedPolicy.digest == reviewReceipt.sha256 &&
                                approvedPolicy.revision == currentPolicy.revision) {
                                "Batch policy changed; reopen the archive review"
                            }
                            val effective = currentPolicy.effectiveMode().takeUnless { it == "ASK" }?.let { ModReplacementMode.valueOf(it) }
                            check(prior.replacementMode == (effective ?: ModReplacementMode.CLEAN_REPLACE) &&
                                prior.category == currentPolicy.effectiveCategory() &&
                                prior.replacementOverrides == currentPolicy.modModes.mapValues { ModReplacementMode.valueOf(it.value) }) {
                                "Archive review does not match the batch policy"
                            }
                        } else check(approvedPolicy == null && prior.replacementOverrides.isEmpty()) { "Batch membership changed" }
                        val result = synchronized(fileManager) {
                            val updateStore = AdvancedUpdateStore(context)
                            updateStore.withVerified(
                                if (updateStore.requiresReview(reviewReceipt.source, reviewReceipt.modId, reviewReceipt.fileId))
                                    fileManager.observeInstalledModsForInstallReview(prior.manifests.map { it.uniqueID }.toSet(), prior.storageProvider) else emptyList(),
                                reviewReceipt.source, reviewReceipt.modId, reviewReceipt.fileId, prior
                            ) {
                                // An explicit review consumes any earlier automatic permission before a live write.
                                if (reviewReceipt.autoScope != null) pending.disableAuto(reviewReceipt)
                                if (member != null) fileManager.installFromZip(archive, prior.approvalKey,
                                    prior.replacementMode, prior.category, prior.replacementOverrides, prior.storageProvider, stopped)
                                else {
                                    if (reviewReceipt.importKey != null) {
                                        val decision = pending.localDecision(reviewReceipt)
                                        check((decision?.mode ?: ModReplacementMode.CLEAN_REPLACE) == prior.replacementMode &&
                                            decision?.category.orEmpty() == prior.category) { "Saved review changed; reopen the archive" }
                                    }
                                    fileManager.installFromZip(archive, prior.approvalKey, prior.replacementMode, prior.category,
                                        approvedProvider = prior.storageProvider, stopped = stopped,
                                        checkImportDependencies = reviewReceipt.importKey != null,
                                        beforeCommit = { pending.beginLocalInstall(reviewReceipt, prior.approvalKey) })
                                }
                            }
                        }
                        if (result is InstallResult.Success) {
                            if (reviewReceipt.jobId.isNotBlank()) {
                                check(ModDownloadJournal(context).update(reviewReceipt.jobId, "INSTALLED",
                                    detail = "Approved and installed")) {
                                    "Installed archive requires manual state reconciliation"
                                }
                            }
                            pending.clear()
                            ModReplacementChoices.forget(reviewReceipt.jobId)
                        }
                        result
                    }
                    when (installedResult) {
                        is InstallResult.Success -> {
                            // The installation is already committed. A metadata write failure
                            // must not falsely report an installation failure or retry the ZIP.
                            var metadataSaved = true
                            try { dataStore.recordInstalledProfileMods(installedResult.mods) }
                            catch (e: Exception) { metadataSaved = false; AppLogger.e(TAG, "Profile membership update failed", e) }
                            if (reviewReceipt.source != "local") {
                                try {
                                    installedResult.mods.forEach { mod ->
                                        dataStore.setModMetadata(mod.manifest.uniqueID,
                                            com.sdvsync.mods.ModMetadata(
                                                installedFrom = "${reviewReceipt.source}:${reviewReceipt.modId}",
                                                installedAt = System.currentTimeMillis()))
                                    }
                                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                    throw cancelled
                                } catch (metadataError: Exception) {
                                    metadataSaved = false
                                    AppLogger.e(TAG, "Install succeeded, metadata update failed", metadataError)
                                }
                            }
                            _state.update { it.copy(pendingReceiptReady = false, pendingPreview = null, pendingReplacement = null,
                                importMessage = "Installed: ${installedResult.mods.joinToString { m -> m.manifest.name }}" +
                                    if (metadataSaved) "" else " (source metadata could not be saved)") }
                            // ModFileManager publishes the committed destination delta to all local owners.
                        }
                        is InstallResult.Error -> _state.update {
                            it.copy(importMessage = "Installation rejected: ${installedResult.message}") }
                    }
                } catch (e: Exception) {
                    AppLogger.e(TAG, "Reviewed mod installation failed", e)
                    _state.update { it.copy(importMessage = "Installation failed: ${e.message}") }
                } finally {
                    _state.update { it.copy(isApplyingReview = false) }
                    reviewAction.set(false)
                    refreshSafetyState()
                }
            } finally { activity.close() }
        }
    }

    fun discardPendingReview(reviewed: ModManagerState = _state.value) {
        if (!reviewed.canDiscardReviewed || !reviewAction.compareAndSet(false, true)) return
        reviewGeneration.incrementAndGet()
        _state.update { it.copy(isApplyingReview = true, isPreparingReview = false) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val receipt = requireNotNull(pending.headReceipt()) { "Review receipt is missing" }
                check(reviewed.matchesReceipt(receipt)) {
                    "Review head changed; reopen it"
                }
                pending.withReceipt(receipt) {
                if (receipt.jobId.isNotBlank()) {
                    val row = ModDownloadJournal(context).list().firstOrNull { it.id == receipt.jobId }
                    check(row != null && row.source == receipt.source &&
                        row.modId == receipt.modId && row.fileId == receipt.fileId &&
                        row.status in setOf("REVIEW_REQUIRED", "BLOCKED")) {
                        "Cannot discard uncertain installation evidence"
                    }
                    check(ModDownloadJournal(context).update(receipt.jobId, "DISCARDED",
                        detail = "Archive discarded without installation")) {
                        "Review state changed; no receipt was discarded"
                    }
                }
                pending.clear()
                ModReplacementChoices.forget(receipt.jobId)
                }
                _state.update { it.copy(pendingReceiptReady = false, pendingPreview = null,
                    pendingReviewError = null, importMessage = "Archive discarded") }
            } catch (e: Exception) {
                _state.update { old -> old.copy(importMessage = "Cannot discard: ${reviewProblem(e)}") }
            } finally {
                _state.update { it.copy(isApplyingReview = false) }
                reviewAction.set(false)
                refreshSafetyState()
            }
        }
    }

    suspend fun pendingStorageRecovery() = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val journals = fileManager.pendingStorageRecovery()
        if (dataStore.profileSelection.first().pending) (journals + "Profile selection metadata").distinct() else journals
    }

    suspend fun recoverReviewedStorage(stopped: Boolean) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        workspaceProfileLock.withLock {
            val observed = if (com.sdvsync.BuildConfig.CBNX_LAB) GameSessionObservation.UNKNOWN
                else fileManager.installation.observeGameSession(context)
            fileManager.recoverReviewedStorage(stopped, observed)
            val selected = dataStore.profileSelection.first()
            if (selected.pending) reconcilePendingProfile(selected)
        }
        refreshRetainedSnapshots()
        if (localInventoryVisible.get()) ensureLocalInventory()
    }

    suspend fun previewRetainedSnapshot(id: String) = kotlinx.coroutines.withContext(Dispatchers.IO) { fileManager.previewSnapshotRestore(id) }

    fun restoreRetainedSnapshot(id: String) = restoreRetainedSnapshotCommand(id, null, true)

    fun restoreRetainedSnapshot(review: ModFileManager.SnapshotRestoreReview, stopped: Boolean) =
        restoreRetainedSnapshotCommand(review.snapshotId, review, stopped)

    private fun restoreRetainedSnapshotCommand(id: String, prior: ModFileManager.SnapshotRestoreReview?, stopped: Boolean) {
        if (_state.value.isRestoringSnapshot) return
        _state.update { it.copy(isRestoringSnapshot = true, importMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.MOD_RESTORE)
            try {
                runCatching {
                    run {
                        val observation = if (com.sdvsync.BuildConfig.CBNX_LAB) GameSessionObservation.UNKNOWN
                            else fileManager.installation.observeGameSession(context)
                        check(stopped && observation != GameSessionObservation.RUNNING) { "Close the game before restoring" }
                    }
                    val review = prior ?: fileManager.previewSnapshotRestore(id)
                    fileManager.restoreReviewedSnapshot(review, stopped)
                }.onSuccess { restored ->
                    _state.update { it.copy(importMessage = if (restored) "Mod restored from snapshot" else "Snapshot not found") }
                    if (restored) {
                        reviewGeneration.incrementAndGet()
                        _state.update { it.copy(pendingPreview = null, pendingPolicyReady = false,
                            isPreparingReview = false,
                            pendingReviewError = if (it.hasPendingReview) "Installed files changed; refresh review" else null) }
                        if (localInventoryVisible.get()) ensureLocalInventory()
                    }
                }.onFailure { error ->
                    _state.update { it.copy(importMessage = "Restore failed: ${error.message}") }
                }
                _state.update { it.copy(isRestoringSnapshot = false) }
                // Restored folder may invalidate the current review, but do not prepare an
                // unrelated pending ZIP just because the Backups workspace was used.
                refreshRetainedSnapshots()
            } finally { activity.close() }
        }
    }

    fun clearImportMessage() {
        _state.update { it.copy(importMessage = null) }
    }

    private fun folderExpansion(scope: String?, grouping: LocalFolderGrouping): FolderExpansion {
        if (scope == null) return FolderExpansion()
        val key = "folder_expansion_:$scope:${grouping.name}"
        return FolderExpansion(listPrefs.getBoolean("$key:default", true),
            listPrefs.getStringSet("$key:exceptions", null)?.toSet().orEmpty())
    }

    private fun ModManagerState.withFolderInventory(scope: String?, categories: Set<String>): ModManagerState {
        return copy(folderScope = scope, physicalCategories = categories,
            selectedModIds = if (scope == folderScope) selectedModIds else emptySet(),
            selectionMode = scope != null && scope == folderScope && selectionMode,
            expandedLocalRows = if (scope == folderScope) expandedLocalRows else emptySet(),
            folderExpansion = if (scope == folderScope) folderExpansion else this@ModManagerViewModel.folderExpansion(scope, folderGrouping))
    }

    fun setFolderGrouping(grouping: LocalFolderGrouping) {
        _state.update { it.copy(folderGrouping = grouping, groupBySort = grouping == LocalFolderGrouping.SORT,
            folderExpansion = folderExpansion(it.folderScope, grouping), projectionPending = true) }
        saveListPreferences()
        updateDisplayedMods()
    }

    private fun changeFolderExpansion(transform: (FolderExpansion) -> FolderExpansion) {
        val state = _state.value
        if (state.folderScope == null || state.searchQuery.isNotBlank()) return
        val expansion = transform(state.folderExpansion)
        val key = "folder_expansion_:${state.folderScope}:${state.folderGrouping.name}"
        listPrefs.edit().putBoolean("$key:default", expansion.defaultExpanded)
            .putStringSet("$key:exceptions", expansion.exceptions).apply()
        _state.update { if (it.folderScope == state.folderScope && it.folderGrouping == state.folderGrouping)
            it.copy(folderExpansion = expansion, projectionPending = true) else it }
        updateDisplayedMods()
    }

    fun toggleFolder(key: String) = changeFolderExpansion { it.toggle(key) }
    fun expandAllFolders(expand: Boolean) = changeFolderExpansion { FolderExpansion(expand) }

    private fun currentFolder(group: LocalFolderGroup, expectedScope: String?): ModManagerState? {
        val state = _state.value
        if (state.projectionPending || state.folderScope == null || state.folderScope != expectedScope ||
            state.folderScope != fileManager.verifiedInventoryScope() ||
            state.folderProjection.rows.none { it is LocalFolderRow.Header && it.group == group }) return null
        return state
    }

    fun changeFolderMembership(group: LocalFolderGroup, enable: Boolean, expectedScope: String? = _state.value.folderScope) {
        val state = currentFolder(group, expectedScope) ?: return
        if (group.eligibleIds.isEmpty()) return
        val expected = LocalSelectionIdentity.eligible(state.installedMods).filterKeys { it in group.eligibleIds }
        if (expected.keys != group.eligibleIds) return
        stageWorkspaceGesture(null, group.eligibleIds.associateWith { enable }, {}, state.folderScope, group.physicalPath,
            expectedInstances = expected)
    }

    fun setFolderSelection(group: LocalFolderGroup, select: Boolean, expectedScope: String? = _state.value.folderScope) {
        val opened = currentFolder(group, expectedScope) ?: return
        _state.update { state ->
            if (state.folderScope != opened.folderScope || state.projectionPending ||
                state.folderProjection.rows.none { it is LocalFolderRow.Header && it.group == group }) return@update state
            val ids = if (select) state.selectedModIds + group.eligibleIds else state.selectedModIds - group.eligibleIds
            if (ids.size <= ModSelectionPolicy.MAX_SELECTION) state.copy(selectionMode = true, selectedModIds = ids, bulkPreview = null)
            else state.copy(profileMessage = "Selection limit reached; clear some selected mods first")
        }
    }

    fun setFilter(filter: ModFilter) {
        _state.update { it.copy(filter = filter, projectionPending = true, bulkPreview = null) }
        saveListPreferences()
        updateDisplayedMods()
    }

    fun setSortOrder(order: ModSortOrder) {
        _state.update { it.copy(sortOrder = order, sortReversed = if (it.sortOrder == order) it.sortReversed else false,
            groupMode = if (it.groupMode == ModGroupMode.BY_AUTHOR) ModGroupMode.ALL else it.groupMode,
            groupBySort = it.groupBySort && order.canGroup, projectionPending = true,
            folderGrouping = if (it.folderGrouping == LocalFolderGrouping.SORT && !order.canGroup) LocalFolderGrouping.NONE else it.folderGrouping,
            folderExpansion = if (it.folderGrouping == LocalFolderGrouping.SORT && !order.canGroup)
                folderExpansion(it.folderScope, LocalFolderGrouping.NONE) else it.folderExpansion) }
        saveListPreferences()
        updateDisplayedMods()
    }

    fun setSortReversed(reversed: Boolean) {
        _state.update { it.copy(sortReversed = reversed, projectionPending = true) }
        saveListPreferences()
        updateDisplayedMods()
    }

    fun setGroupBySort(group: Boolean) {
        _state.update { it.copy(groupBySort = group && it.sortOrder.canGroup,
            groupMode = if (it.groupMode == ModGroupMode.BY_AUTHOR) ModGroupMode.ALL else it.groupMode,
            folderGrouping = if (group && it.sortOrder.canGroup) LocalFolderGrouping.SORT else LocalFolderGrouping.NONE,
            folderExpansion = folderExpansion(it.folderScope, if (group && it.sortOrder.canGroup) LocalFolderGrouping.SORT else LocalFolderGrouping.NONE),
            projectionPending = true) }
        saveListPreferences()
        updateDisplayedMods()
    }

    fun setSearchFields(fields: Set<LocalSearchField>) {
        _state.update { it.copy(searchFields = fields, projectionPending = true, bulkPreview = null) }
        saveListPreferences()
        updateDisplayedMods()
    }

    fun setUpdatableOnly(enabled: Boolean) {
        _state.update { it.copy(updatableOnly = enabled, projectionPending = true, bulkPreview = null) }
        saveListPreferences()
        updateDisplayedMods()
    }

    fun setSearchQuery(query: String) {
        _state.update { it.copy(searchQuery = query, projectionPending = true, bulkPreview = null) }
        updateDisplayedMods()
    }

    // M25-03 R1: explicit, visible metadata-only selection. No file changes.
    fun setGroupMode(mode: ModGroupMode) {
        _state.update { it.copy(groupMode = if (mode == ModGroupMode.BY_AUTHOR) ModGroupMode.ALL else mode,
            sortOrder = if (mode == ModGroupMode.BY_AUTHOR) ModSortOrder.AUTHOR else it.sortOrder,
            groupBySort = if (mode == ModGroupMode.BY_AUTHOR) true else it.groupBySort,
            folderGrouping = if (mode == ModGroupMode.BY_AUTHOR) LocalFolderGrouping.AUTHOR else it.folderGrouping,
            folderExpansion = if (mode == ModGroupMode.BY_AUTHOR) folderExpansion(it.folderScope, LocalFolderGrouping.AUTHOR) else it.folderExpansion,
            projectionPending = true, bulkPreview = null) }
        saveListPreferences()
        updateDisplayedMods()
    }

    fun setSelectionMode(enabled: Boolean) {
        _state.update { it.copy(selectionMode = enabled, selectedModIds = emptySet(), bulkPreview = null) }
    }

    data class LocalViewport(val key: String?, val index: Int, val offset: Int)
    private val localViewports = LinkedHashMap<Pair<String, String>, LocalViewport>()
    fun localViewport(scope: String?, surface: String): LocalViewport? =
        scope?.let { localViewports[it to surface] }
    fun saveLocalViewport(scope: String, surface: String, viewport: LocalViewport) {
        if (_state.value.folderScope != scope) return
        localViewports[scope to surface] = viewport
        if (localViewports.size > 16) localViewports.remove(localViewports.keys.first())
    }

    fun toggleLocalRowExpansion(key: String, scope: String?) {
        _state.update { state ->
            if (scope == null || state.folderScope != scope) state
            else state.copy(expandedLocalRows = if (key in state.expandedLocalRows)
                state.expandedLocalRows - key else state.expandedLocalRows + key)
        }
    }

    fun startModSelection(uniqueId: String, expectedInstance: String? = null, scope: String? = _state.value.folderScope) {
        changeRowSelection(uniqueId, expectedInstance, scope, true)
    }

    fun clearModSelection() {
        _state.update { it.copy(selectedModIds = emptySet(), bulkPreview = null) }
    }

    fun selectVisibleMods() {
        _state.update { old ->
            if (!selectionReady(old) || !old.selectionMode) old
            else {
                val eligible = LocalSelectionIdentity.eligible(old.installedMods)
                val visible = old.folderProjection.visibleMods.map { ModSelectionPolicy.normalized(it.manifest.uniqueID) }
                    .filter { it in eligible }.toSet()
                val next = LocalSelectionIdentity.merge(old.selectedModIds, visible)
                if (next == null) old.copy(profileMessage = "Selection limit reached; clear some selected mods first")
                else old.copy(selectedModIds = next, bulkPreview = null)
            }
        }
    }

    private fun selectionReady(state: ModManagerState): Boolean =
        !state.projectionPending && state.error == null && state.folderScope != null &&
            state.folderScope == fileManager.verifiedInventoryScope()

    fun toggleSelectedMod(uniqueId: String, expectedInstance: String? = null, scope: String? = _state.value.folderScope) {
        changeRowSelection(uniqueId, expectedInstance, scope, false)
    }

    private fun changeRowSelection(uniqueId: String, expectedInstance: String?, scope: String?, start: Boolean) {
        val id = ModSelectionPolicy.normalized(uniqueId)
        _state.update { old ->
            val actual = LocalSelectionIdentity.eligible(old.installedMods)[id]
            if (!selectionReady(old) || old.folderScope != scope || (!start && !old.selectionMode) ||
                actual == null || (expectedInstance != null && expectedInstance != actual) ||
                old.folderProjection.visibleMods.none { ModSelectionPolicy.normalized(it.manifest.uniqueID) == id }) old
            else {
                val next = if (!start && id in old.selectedModIds) old.selectedModIds - id
                    else LocalSelectionIdentity.merge(old.selectedModIds, setOf(id))
                if (next == null) old.copy(profileMessage = "Selection limit reached; clear some selected mods first")
                else old.copy(selectionMode = true, selectedModIds = next, bulkPreview = null)
            }
        }
    }

    fun changeSelectedWorkspaceMembership(enable: Boolean, scope: String?, expected: Map<String, String>) {
        val state = _state.value
        if (!state.selectionMode || !selectionReady(state) || state.folderScope != scope ||
            expected.isEmpty() || expected.keys != state.selectedModIds ||
            !LocalSelectionIdentity.eligible(state.installedMods).entries.containsAll(expected.entries)) {
            _state.update { it.copy(profileMessage = "Selection changed; review the selected mods and retry") }
            return
        }
        stageWorkspaceGesture(null, expected.keys.associateWith { enable }, {}, scope,
            expectedInstances = expected)
    }

    fun changeRowWorkspaceMembership(mod: InstalledMod, enable: Boolean, scope: String?) {
        if (scope == null) return
        val id = ModSelectionPolicy.normalized(mod.manifest.uniqueID)
        stageWorkspaceGesture(null, mapOf(id to enable), {}, scope,
            expectedInstances = mapOf(id to LocalSelectionIdentity.witness(mod)))
    }

    fun previewSelectedMods(enable: Boolean) {
        val selected = _state.value.takeIf { it.selectionMode && !it.projectionPending && !it.isPreparingBulkPreview }
            ?.selectedModIds?.takeIf { it.isNotEmpty() } ?: return
        _state.update { it.copy(isPreparingBulkPreview = true, bulkPreview = null,
            gameStatusForBulk = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val verified = fileManager.previewBulkWithWitness(selected, enable, production = !com.sdvsync.BuildConfig.CBNX_LAB)
                _state.update { current ->
                    val sameInventory = ModCompatibility.fingerprint(current.installedMods) ==
                        verified.inventoryFingerprint
                    if (!current.selectionMode || current.selectedModIds != selected || !sameInventory)
                        current.copy(isPreparingBulkPreview = false,
                            profileMessage = "Mod inventory changed; preview again")
                    else current.copy(isPreparingBulkPreview = false, bulkPreview = verified)
                }
            } catch (error: Exception) {
                AppLogger.e(TAG, "Bulk filesystem review could not be verified", error)
                _state.update { it.copy(isPreparingBulkPreview = false, bulkPreview = null,
                    profileMessage = "Bulk preview unavailable; no mod folders were changed: ${error.message.orEmpty().take(160)}") }
            }
        }
    }

    /** Manual diagnostic only: NEVER authorization for a live Mods write. */
    fun checkGameStatusForBulk() {
        val opened = _state.value.bulkPreview ?: return
        if (opened.filesystemWitness == null || _state.value.isCheckingGameStatus) return
        _state.update { it.copy(isCheckingGameStatus = true, gameStatusForBulk = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val observation = fileManager.installation.observeGameSession(context)
            _state.update { state ->
                if (state.bulkPreview !== opened) state.copy(isCheckingGameStatus = false)
                else state.copy(isCheckingGameStatus = false, gameStatusForBulk = observation)
            }
        }
    }

    fun dismissBulkPreview() {
        if (_state.value.isApplyingBulkSelection) return
        _state.update { it.copy(bulkPreview = null, isCheckingGameStatus = false,
            gameStatusForBulk = null) }
    }

    private val organizationAction = java.util.concurrent.atomic.AtomicBoolean(false)
    private val _organization = MutableStateFlow(ModOrganizationState())
    val organization: StateFlow<ModOrganizationState> = _organization.asStateFlow()
    private val organizationGeneration = java.util.concurrent.atomic.AtomicLong()

    fun loadOrganization() {
        if (organizationAction.get()) return
        val generation = organizationGeneration.incrementAndGet()
        _organization.value = ModOrganizationState(loading = true)
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { fileManager.organizationInventory() }
            val recovery = fileManager.organizationRecoveryPending()
            _organization.update { if (organizationGeneration.get() == generation) it.copy(
                loading = false, inventory = result.getOrNull(), recoveryPending = recovery,
                error = result.exceptionOrNull()?.message?.take(250)) else it }
        }
    }

    fun previewOrganization(request: OrganizationRequest) {
        if (organizationAction.get()) return
        val generation = organizationGeneration.incrementAndGet()
        _organization.update { it.copy(loading = true, preview = null, error = null, message = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching { fileManager.previewOrganization(request) }
            val recovery = fileManager.organizationRecoveryPending()
            _organization.update { if (organizationGeneration.get() == generation) it.copy(
                loading = false, preview = result.getOrNull(), recoveryPending = recovery,
                observation = null, error = result.exceptionOrNull()?.message?.take(250)) else it }
        }
    }

    fun executeOrganization(request: OrganizationRequest) {
        runOrganizationAction(true) { observation ->
            check(!dataStore.profileSelection.first().pending) { "Finish profile recovery before organizing folders" }
            check(observation != GameSessionObservation.RUNNING) { "Close the game before changing mod folders" }
            val plan = fileManager.previewOrganization(request)
            fileManager.requireDirectMutationAllowed()
            fileManager.commitOrganization(plan, true, observation).also { count ->
                if (count > 0 && request.expectedScope != null) remapFolderExpansion(request.expectedScope, plan.steps)
            }
        }
    }

    private fun remapFolderExpansion(scope: String, steps: List<com.sdvsync.mods.OrganizationStep>) {
        val old = folderExpansion(scope, LocalFolderGrouping.PHYSICAL)
        val mapped = old.exceptions.mapNotNull { key ->
            val path = key.removePrefix("physical:")
            val move = steps.firstOrNull { it.from.isNotEmpty() && (path == it.from || path.startsWith("${it.from}/")) }
            if (move == null) key else if (move.to.isEmpty()) null else "physical:" + move.to + path.removePrefix(move.from)
        }.toSet()
        val key = "folder_expansion_:$scope:${LocalFolderGrouping.PHYSICAL.name}"
        listPrefs.edit().putStringSet("$key:exceptions", mapped).apply()
        _state.update { if (it.folderScope == scope && it.folderGrouping == LocalFolderGrouping.PHYSICAL)
            it.copy(folderExpansion = old.copy(exceptions = mapped), projectionPending = true) else it }
        updateDisplayedMods()
    }

    fun dismissOrganizationPreview() {
        if (organizationAction.get()) return
        organizationGeneration.incrementAndGet()
        _organization.update { it.copy(preview = null, loading = false, observation = null) }
    }

    private fun runOrganizationAction(stopped: Boolean, apply: suspend (GameSessionObservation) -> Int) {
        if (!stopped || !organizationAction.compareAndSet(false, true)) return
        organizationGeneration.incrementAndGet()
        _organization.update { it.copy(committing = true, loading = false, error = null, message = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.MOD_BULK)
            try {
                var count: Int? = null
                var error: String? = null
                var observation: GameSessionObservation? = null
                try {
                    val observed = fileManager.installation.observeGameSession(context)
                    observation = observed
                    count = workspaceProfileLock.withLock { apply(observed) }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (e: Exception) { error = e.message?.take(250) ?: "Organization could not be completed" }
                finally {
                    val refreshed = runCatching { fileManager.organizationInventory() }
                    val recovery = fileManager.organizationRecoveryPending()
                    _organization.update { it.copy(preview = null, committing = false,
                        inventory = refreshed.getOrNull(), recoveryPending = recovery, observation = observation,
                        message = count?.let { n -> if (n == 0) "Recovery completed" else "Completed $n reviewed folder changes. Undo is available." },
                        error = error ?: refreshed.exceptionOrNull()?.message?.take(250)) }
                    organizationAction.set(false)
                    if (count != null) ensureLocalInventory()
                }
            } finally { activity.close() }
        }
    }

    fun confirmOrganization(approved: OrganizationPreview, stopped: Boolean) {
        if (_organization.value.preview !== approved) return
        runOrganizationAction(stopped) { observation ->
            check(!dataStore.profileSelection.first().pending) { "Finish profile recovery before organizing folders" }
            check(_organization.value.preview === approved) { "Organization review changed" }
            fileManager.commitOrganization(approved, stopped, observation)
        }
    }

    fun recoverOrganization(stopped: Boolean) {
        if (!_organization.value.recoveryPending) return
        runOrganizationAction(stopped) { observation ->
            fileManager.recoverInterruptedOrganization(stopped, observation)
            0
        }
    }

    fun confirmReviewedSelection(approved: ModBulkPreview, stopped: Boolean) {
        if (!stopped || _state.value.bulkPreview !== approved || !organizationAction.compareAndSet(false, true)) return
        _state.update { it.copy(isApplyingBulkSelection = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.MOD_BULK)
            try {
                var committed = false
                try {
                    val observation = fileManager.installation.observeGameSession(context)
                    check(_state.value.bulkPreview === approved) { "Bulk review changed" }
                    val count = fileManager.commitReviewedSelection(approved, stopped, observation)
                    committed = true
                    _state.update { it.copy(profileMessage = "Changed $count mod folders. Undo in Organize.") }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (e: Exception) {
                    _state.update { it.copy(profileMessage = e.message?.take(250) ?: "Bulk action refused") }
                } finally {
                    _state.update { it.copy(isApplyingBulkSelection = false, bulkPreview = null, gameStatusForBulk = null) }
                    organizationAction.set(false)
                    if (committed) ensureLocalInventory()
                }
            } finally { activity.close() }
        }
    }

    // ── Profiles ─────────────────────────────────────────────────────────

    /** Observe only the adapter-owned local Saves directory, not arbitrary imported paths. */
    private fun localLoadoutSaves(): List<String> {
        check(!com.sdvsync.BuildConfig.CBNX_LAB) { "Production saves unavailable in isolated lab" }
        val root = fileManager.installation.requireLocation(InstallationLocation.SAVES,
            InstallationCapability.SAVE_PROFILE_BINDINGS)
        check(PlatformStoragePaths.inspect(root).safe &&
            java.nio.file.Files.isDirectory(root.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            "Local Saves folder unavailable"
        }
        val names = mutableListOf<String>()
        var visited = 0
        java.nio.file.Files.newDirectoryStream(root.toPath()).use { stream ->
            for (path in stream) {
                check(++visited <= 2048) { "Save scan limit reached" }
                val name = path.fileName.toString()
                if (!AdvancedLoadoutPolicy.validSaveName(name) || !PlatformStoragePaths.inspect(path.toFile()).safe ||
                    !java.nio.file.Files.isDirectory(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue
                val main = path.resolve(name)
                if (PlatformStoragePaths.inspect(main.toFile()).safe &&
                    java.nio.file.Files.isRegularFile(main, java.nio.file.LinkOption.NOFOLLOW_LINKS)) names += name
                check(names.size <= 512) { "Save count limit reached" }
            }
        }
        return names.sorted()
    }

    suspend fun readAdvancedLoadouts(): AdvancedLoadoutState = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val profiles = dataStore.getProfiles()
        val inventory = runCatching { fileManager.observeProfileInventory() }
        val saves = runCatching { localLoadoutSaves() }
        val receipt = runCatching { fileManager.previousLoadout() }
        val backups = runCatching { fileManager.profileConfigBackups() }
        AdvancedLoadoutState(profiles, inventory.getOrElse { _state.value.installedMods }, saves.getOrDefault(emptyList()),
            runCatching { dataStore.saveProfileBindings() }.getOrDefault(emptyMap()), saves.exceptionOrNull()?.message,
            receipt.getOrNull(), receipt.exceptionOrNull()?.let { "Switch witness unreadable" },
            backups.getOrDefault(emptyList()), backups.exceptionOrNull()?.let { "Private config backups unreadable" },
            inventory.exceptionOrNull()?.message)
    }

    suspend fun createCurrentAdvancedLoadout(name: String): ModProfile = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val mods = fileManager.observeProfileInventory().filter { it.enabled }
        val ids = mods.map { PortableProfileCodec.canonicalId(it.manifest.uniqueID) }.toSet()
        require(ids.size == mods.size) { "Duplicate enabled UniqueID; resolve inventory first" }
        val profile = ModProfile(PortableProfileCodec.checkedName(name), ids)
        dataStore.saveProfile(profile)
        loadProfiles()
        profile
    }

    suspend fun copyAdvancedLoadout(source: ModProfile, target: ModProfile, name: String) =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            val copy = target.copy(id = UUID.randomUUID().toString(), name = PortableProfileCodec.checkedName(name),
                createdAt = now, modifiedAt = now, isProtected = false)
            require(source.id == target.id)
            dataStore.duplicateProfile(source, copy)
            loadProfiles()
            copy
        }

    suspend fun bindAdvancedSave(save: String, profile: ModProfile?) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        if (profile != null) check(save in localLoadoutSaves()) { "Local save is no longer observed" }
        dataStore.bindSaveProfile(save, profile)
    }

    suspend fun readSaveLoadoutWitness(save: String): SaveModAssociation? = kotlinx.coroutines.withContext(Dispatchers.IO) {
        check(save in localLoadoutSaves()) { "Local save is no longer observed" }
        dataStore.getSaveModAssociation(save)
    }

    suspend fun saveHistoricalLoadout(save: String, observed: SaveModAssociation, name: String): ModProfile =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            check(save in localLoadoutSaves() && dataStore.getSaveModAssociation(save) == observed) { "Save association changed" }
            val profile = ModProfile(PortableProfileCodec.checkedName(name),
                observed.enabledMods.map { PortableProfileCodec.canonicalId(it.uniqueID) }.toSet())
            dataStore.saveProfile(profile)
            loadProfiles()
            profile
        }

    suspend fun importAdvancedLoadout(uri: Uri): ModProfile = kotlinx.coroutines.withContext(Dispatchers.IO) {
        PortableProfileCodec.import(requireNotNull(context.contentResolver.openInputStream(uri)))
    }

    suspend fun saveAdvancedImported(profile: ModProfile, name: String): ModProfile = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val copy = profile.copy(id = UUID.randomUUID().toString(), name = PortableProfileCodec.checkedName(name),
            createdAt = now, modifiedAt = now, isProtected = false)
        dataStore.saveProfile(copy)
        loadProfiles()
        copy
    }

    suspend fun deleteAdvancedLoadout(profile: ModProfile) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        dataStore.editReviewedProfile(profile, null)
        loadProfiles()
    }

    suspend fun saveAdvancedNote(profile: ModProfile, uniqueId: String, note: String) =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val id = PortableProfileCodec.canonicalId(uniqueId.trim())
            require(note.length <= 1200 && '\u0000' !in note)
            val notes = profile.notes.toMutableMap()
            if (note.isBlank()) notes.remove(id) else notes[id] = note
            dataStore.editReviewedProfile(profile, profile.copy(notes = notes, modifiedAt = System.currentTimeMillis()))
            loadProfiles()
        }

    suspend fun exportAdvancedLoadout(profile: ModProfile, uri: Uri) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        check(dataStore.getProfiles().singleOrNull { it.id == profile.id } == profile) { "Profile changed; export again" }
        requireNotNull(context.contentResolver.openOutputStream(uri, "w")).use { it.write(PortableProfileCodec.export(profile)) }
    }

    suspend fun previewAdvancedLoadout(profile: ModProfile, includeRequired: Boolean, omitMissing: Boolean,
        undo: ProfileSwitchReceipt? = null): LoadoutPlan = kotlinx.coroutines.withContext(Dispatchers.IO) {
        fileManager.previewLoadout(profile, includeRequired, omitMissing, undo)
    }

    suspend fun switchAdvancedLoadout(plan: LoadoutPlan, stopped: Boolean, undo: ProfileSwitchReceipt? = null): Int =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            check(!RootWorkspaceStore.observe(context).value.enabled) { "Switch to stock storage before physical deployment" }
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.MOD_PROFILE)
            try {
                check(dataStore.profileSelection.first().deployment == null) { "Finish pending profile deployment first" }
                if (undo == null) check(dataStore.getProfiles().singleOrNull { it.id == plan.source.id } == plan.source) {
                    "Saved profile changed; review again"
                }
                val observation = if (com.sdvsync.BuildConfig.CBNX_LAB) GameSessionObservation.UNKNOWN
                    else fileManager.installation.observeGameSession(context)
                val result = if (undo == null) applyWorkspaceProfile(WorkspaceProfileReview(plan.source, plan, dataStore.ensureDefaultProfile().activeId), stopped)
                else fileManager.undoReviewedLoadout(undo, plan, stopped, observation)
                ensureLocalInventory()
                result
            } finally { activity.close() }
        }

    suspend fun captureAdvancedConfigs(profile: ModProfile): ProfileConfigBackup = kotlinx.coroutines.withContext(Dispatchers.IO) {
        check(dataStore.getProfiles().singleOrNull { it.id == profile.id } == profile) { "Profile changed; review again" }
        fileManager.captureProfileConfigs(profile)
    }

    suspend fun previewAdvancedConfig(snapshot: String, id: String): ProfileConfigReview =
        kotlinx.coroutines.withContext(Dispatchers.IO) { fileManager.previewProfileConfig(snapshot, id) }

    suspend fun restoreAdvancedConfig(review: ProfileConfigReview, stopped: Boolean) =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            fileManager.restoreProfileConfig(review, stopped, if (com.sdvsync.BuildConfig.CBNX_LAB)
                GameSessionObservation.UNKNOWN else fileManager.installation.observeGameSession(context))
        }

    suspend fun removeAdvancedConfigBackup(id: String) =
        kotlinx.coroutines.withContext(Dispatchers.IO) { fileManager.removeProfileConfigBackup(id) }

    private suspend fun reconcilePendingProfile(selected: ModDataStore.ProfileSelection) {
        val scope = selected.deployment?.scope
        val current = if (scope == null) fileManager.observeProfileInventory()
            else fileManager.observeWorkspaceDeploymentInventory(scope)
        dataStore.reconcileWorkspaceProfileTransition(ModCompatibility.fingerprint(current), scope)
    }

    private fun loadProfiles() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                workspaceProfileLock.withLock {
                    val displayed = _state.value
                    val initialIds = if (!displayed.isLoading && !displayed.inventoryReconciling && displayed.error == null)
                        fileManager.cachedDisplayInventory()?.mods?.let { mods ->
                            ProfileWorkspacePolicy.enabled(mods).filter(AdvancedLoadoutPolicy::validId).toSet()
                        } else null
                    val selected = dataStore.ensureDefaultProfile(initialIds)
                    val priorOverlay = _state.value.pendingMembership
                    _state.update { it.copy(pendingMembership = deploymentOverlay(selected, it.installedMods)) }
                    if (priorOverlay != _state.value.pendingMembership) updateDisplayedMods()
                    if (selected.pending) {
                        check(selected.deployment == null || selected.deployment.scope == fileManager.verifiedInventoryScope()) {
                            "Restore original Mods storage for profile recovery"
                        }
                        reconcilePendingProfile(selected)
                    }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) {
                AppLogger.e(TAG, "Profile refresh refused", e)
                _state.update { it.copy(profileMessage = "Profile refresh: ${e.message ?: "review storage"}") }
            }
        }
    }

    suspend fun previewWorkspaceProfile(profile: ModProfile): WorkspaceProfileReview = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val state = dataStore.ensureDefaultProfile(ProfileWorkspacePolicy.enabled(fileManager.observeProfileInventory()))
        check(state.seeded) { "Default profile could not be initialized from this inventory" }
        check(!state.pending)
        check(state.profiles.singleOrNull { it.id == profile.id } == profile) { "Profile changed; retry" }
        WorkspaceProfileReview(profile, fileManager.previewLoadout(profile, false, false), state.activeId)
    }

    fun selectWorkspaceProfile(profile: ModProfile, onComplete: () -> Unit = {}) =
        stageWorkspaceGesture(profile.id, emptyMap(), onComplete)

    suspend fun previewWorkspaceMembership(ids: Set<String>, enable: Boolean): WorkspaceProfileReview =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val observed = fileManager.observeProfileInventory()
            val state = dataStore.ensureDefaultProfile(ProfileWorkspacePolicy.enabled(observed))
            check(state.seeded) { "Default profile could not be initialized from this inventory" }
            check(!state.pending)
            val source = state.profiles.single { it.id == state.activeId }
            val target = ProfileWorkspacePolicy.membership(source, observed, ids, enable)
            val plan = fileManager.previewLoadout(target, false, false)
            check(plan.preview.fingerprint == ModCompatibility.fingerprint(observed)) { "Inventory changed; retry" }
            WorkspaceProfileReview(source, plan, state.activeId, AdvancedLoadoutPolicy.ids(source) - observed.map { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }.toSet())
        }

    /** The durable target is the queue. A newer token supersedes unstarted work; a
     * verified older physical transaction may finish but cannot clear the newer target. */
    private fun deploymentOverlay(selection: ModDataStore.ProfileSelection, mods: List<InstalledMod>): Map<String, Boolean> {
        val pending = selection.deployment ?: return emptyMap()
        if (pending.scope != fileManager.verifiedInventoryScope()) return emptyMap()
        val desired = pending.desired.ids(selection.profiles)
        val closure = com.sdvsync.mods.RequiredDependencyGraph(mods).resolve(desired.associateWith { true })
        val effective = desired + closure.changes.filterValues { it }.keys + closure.unchangedPrerequisites
        return mods.groupBy { ModSelectionPolicy.normalized(it.manifest.uniqueID) }
            .filterValues { it.size == 1 }.mapNotNull { (id, copies) ->
                val enabled = id in effective
                if (copies.single().enabled == enabled) null else id to enabled
            }.toMap()
    }

    private fun stageWorkspaceGesture(profileId: String?, requests: Map<String, Boolean>, onComplete: () -> Unit,
        expectedScope: String? = fileManager.verifiedInventoryScope(), expectedFolder: String? = null,
        expectedInstances: Map<String, String>? = null) {
        val state = _state.value
        if (state.rootOperationBusy || RootProfileOperations.state.value.busy || state.profileRecoveryPending || state.inventoryReconciling || _organization.value.committing ||
            (!state.membershipApplying && (state.isApplyingBulkSelection || state.profileTransitionActive || state.isApplyingReview ||
                state.isImportingArchive)) || state.localModAction != null) { onComplete(); return }
        viewModelScope.launch {
            try {
                LocalLibraryTrace.async(if (profileId == null) "CBUX08:stageMembership" else "CBUX08:stageProfile") {
                    // Enqueue on Main in gesture order; only the work inside the lock moves off Main.
                    deploymentGestures.withLock {
                        kotlinx.coroutines.withContext(Dispatchers.Default) {
                            val scope = requireNotNull(fileManager.verifiedInventoryScope()) { "Verify Mods storage with Refresh before retrying" }
                            check(expectedScope == scope) { "Mods storage changed; refresh before retrying" }
                            val mods = requireNotNull(fileManager.cachedDisplayInventory()) { "Refresh local inventory before changing desired state" }.mods
                            if (expectedInstances != null) {
                                check(expectedInstances.keys == requests.keys && LocalSelectionIdentity.eligible(mods).entries.containsAll(expectedInstances.entries)) {
                                    "Selected mod instances changed; refresh and select again"
                                }
                            }
                            if (expectedFolder != null) {
                                val eligible = mods.groupBy { ModSelectionPolicy.normalized(it.manifest.uniqueID) }.filterValues { it.size == 1 }
                                    .filter { (id, copies) -> AdvancedLoadoutPolicy.validId(id) && copies.single().folderName.startsWith("$expectedFolder/") }.keys
                                check(eligible == requests.keys) { "Folder membership changed; refresh and retry" }
                            }
                            val selected = dataStore.ensureDefaultProfile(ProfileWorkspacePolicy.enabled(mods).filter(AdvancedLoadoutPolicy::validId).toSet())
                            check(selected.seeded)
                            if (RootWorkspaceStore.observe(context).value.enabled) {
                                check(!selected.pending && selected.deployment == null && !RootProfileOperations.state.value.busy) {
                                    "Finish the current storage operation first"
                                }
                                RootWorkspaceStore.update(context) { root ->
                                    check(root.enabled)
                                    val source = selected.profiles.singleOrNull { it.id == (profileId ?: root.selectedId) }
                                        ?: error("Select an existing root profile")
                                    if (profileId != null) RootWorkspacePolicy.select(root, source, mods)
                                    else RootWorkspacePolicy.edit(root, source, mods, requests)
                                }
                            } else dataStore.stageDeployment(scope, profileId, requests, mods)
                            _state.update { it.copy(membershipErrors = it.membershipErrors - requests.keys, profileMessage = null) }
                        }
                    }
                }
                startDeploymentWorker()
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { _state.update { it.copy(profileMessage = failure.message,
                membershipErrors = it.membershipErrors + requests.mapValues { (_, enabled) -> enabled to (failure.message ?: "Desired state refused") }) } }
            finally { onComplete() }
        }
    }

    fun changeWorkspaceMembership(ids: Set<String>, enable: Boolean, onComplete: () -> Unit = {}) {
        if (ids.isEmpty()) { onComplete(); return }
        stageWorkspaceGesture(null, ids.map(ModSelectionPolicy::normalized).associateWith { enable }, onComplete)
    }

    fun changeScopedWorkspaceMembership(ids: Set<String>, enable: Boolean, scope: String?) {
        if (scope == null || ids.isEmpty()) return
        stageWorkspaceGesture(null, ids.map(ModSelectionPolicy::normalized).associateWith { enable }, {}, scope)
    }

    /** A private inventory check cannot publish or synchronize a generation.
     * Poll only after an explicit root action has authorized this process. */
    fun refreshPrivateInventory(explicit: Boolean = true) {
        if (!RootWorkspaceStore.observe(context).value.enabled || RootProfileOperations.state.value.busy ||
            (!explicit && !rootInventoryAuthorized.get()) || !rootInventoryProbe.compareAndSet(false, true)) return
        lastRootInventoryProbe = android.os.SystemClock.elapsedRealtime()
        _state.update { it.copy(rootInventoryChecking = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = RootProfileClient().run(RootProfileAction.INVENTORY)
                val snapshot = RootStoreInventory.from(result)
                if (RootWorkspaceStore.observe(context).value.enabled) {
                    rootInventoryAuthorized.set(true)
                    _state.update { it.copy(rootInventorySummary = snapshot.message, rootInventoryIssue = snapshot.hasIssues) }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) {
                // No stale success after denied access or an old module. Avoid
                // repeated root requests until the next explicit user action.
                rootInventoryAuthorized.set(false)
                if (RootWorkspaceStore.observe(context).value.enabled)
                    _state.update { it.copy(rootInventorySummary = failure.message ?: "Private inventory unavailable", rootInventoryIssue = true) }
            } finally {
                rootInventoryProbe.set(false)
                _state.update { it.copy(rootInventoryChecking = false) }
            }
        }
    }

    fun setRootEngine(enabled: Boolean) {
        viewModelScope.launch {
            try {
                deploymentGestures.withLock {
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        val current = _state.value
                        check(!RootProfileOperations.state.value.busy && !current.profileRecoveryPending &&
                            !current.profileTransitionActive && !current.isApplyingBulkSelection &&
                            !current.isApplyingReview && !current.isImportingArchive &&
                            current.deployment == null && !_organization.value.committing) { "Finish the current operation first" }
                        val selected = dataStore.profileSelection.first()
                        check(!selected.pending && selected.deployment == null)
                        if (!enabled && RootWorkspaceStore.observe(context).value.nativeActivation) {
                            val cleared = RootProfileClient().run(RootProfileAction.NATIVE_CLEAR)
                            check(cleared.success) { cleared.description }
                        }
                        RootWorkspaceStore.update(context) { root ->
                            if (!enabled) root.copy(enabled = false)
                            else {
                                val previous = root.selectedId ?: context.getSharedPreferences("root_profiles", Context.MODE_PRIVATE)
                                    .getString("profile", null)
                                val p = selected.profiles.singleOrNull { it.id == previous }
                                    ?: selected.profiles.single { it.id == selected.desired.profileId }
                                RootWorkspacePolicy.select(root.copy(enabled = true), p, current.installedMods)
                            }
                        }
                    }
                }
                if (enabled) refreshPrivateInventory()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { _state.update { it.copy(profileMessage = e.message ?: "Storage engine change refused") } }
        }
    }

    fun setNativeRootActivation(enabled: Boolean) {
        viewModelScope.launch {
            try {
                deploymentGestures.withLock {
                    kotlinx.coroutines.withContext(Dispatchers.IO) {
                        val current = _state.value
                        check(current.rootWorkspace.enabled && !RootProfileOperations.state.value.busy &&
                            !current.profileRecoveryPending && !current.profileTransitionActive &&
                            !current.isApplyingBulkSelection && !current.isApplyingReview &&
                            !current.isImportingArchive && current.deployment == null &&
                            current.localModAction == null && !_organization.value.committing) {
                            "Finish the current operation first"
                        }
                        if (!enabled && RootWorkspaceStore.observe(context).value.nativeActivation) {
                            val cleared = RootProfileClient().run(RootProfileAction.NATIVE_CLEAR)
                            check(cleared.success) { cleared.description }
                        }
                        RootWorkspaceStore.update(context) { it.copy(nativeActivation = enabled) }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { _state.update { it.copy(profileMessage = e.message ?: "Native activation change refused") } }
        }
    }

    internal fun runRootOperation(action: RootProfileAction) {
        viewModelScope.launch {
            try {
                deploymentGestures.withLock {
                    val current = _state.value
                    check(current.rootWorkspace.enabled && !RootProfileOperations.state.value.busy && !rootInventoryProbe.get()) { "Root engine not ready" }
                    val plan = if (action.needsPlan) kotlinx.coroutines.withContext(Dispatchers.Default) {
                        check(!current.isLoading && !current.inventoryReconciling && current.error == null &&
                            !current.profileTransitionActive && !current.profileRecoveryPending &&
                            !current.isApplyingBulkSelection && !current.isApplyingReview && !current.isImportingArchive &&
                            current.deployment == null && current.localModAction == null && !_organization.value.committing) {
                            "Wait for verified inventory and current operations"
                        }
                        check(current.folderScope != null && current.folderScope == fileManager.verifiedInventoryScope()) {
                            "Refresh local Mods before launching"
                        }
                        RootProfilePlan.from(requireNotNull(RootWorkspaceStore.observe(context).value.profile(current.profiles)) { "Select a root profile" }, current.installedMods)
                    } else null
                    check(RootProfileOperations.start(context, action, plan)) { "Could not start root operation" }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { _state.update { it.copy(profileMessage = e.message ?: "Root operation refused") } }
        }
    }

    fun setAutomaticDeployment(value: Boolean) = deploymentAction { dataStore.setDeploymentAutomatic(value) }
    fun applyPendingDeployment() = deploymentAction { dataStore.requestDeployment() }
    fun discardPendingDeployment() = deploymentAction { dataStore.discardDeployment() }
    fun undoDesiredDeployment() = deploymentAction {
        dataStore.undoDeployment(requireNotNull(fileManager.verifiedInventoryScope()) { "Refresh local inventory first" })
    }

    private fun deploymentAction(action: suspend () -> Unit) {
        if (RootWorkspaceStore.observe(context).value.enabled) return
        viewModelScope.launch {
            try {
                deploymentGestures.withLock { action() }
                startDeploymentWorker()
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { _state.update { it.copy(profileMessage = failure.message) } }
        }
    }

    private fun startDeploymentWorker() {
        if (RootWorkspaceStore.observe(context).value.enabled) return
        if (deploymentWorker?.isActive == true) return
        deploymentWorker = viewModelScope.launch {
            try {
                // Short coalescing window for rapid profile/row gestures.
                kotlinx.coroutines.delay(120)
                while (true) {
                    val selected = dataStore.profileSelection.first()
                    val draft = selected.deployment ?: break
                    if (RootWorkspaceStore.observe(context).value.enabled) break
                    val state = _state.value
                    if (!draft.applyRequested || selected.pending || state.inventoryReconciling || state.isLoading ||
                        state.isApplyingReview || state.isImportingArchive || state.localModAction != null ||
                        (state.isApplyingBulkSelection && !state.membershipApplying)) break
                    if (draft.error != null && draft.error !in setOf("Waiting for game to close", "Waiting for original Mods storage")) break
                    if (workspaceProfileActive.value || _organization.value.committing) break
                    if (fileManager.verifiedInventoryScope() != draft.scope || fileManager.cachedDisplayInventory() == null ||
                        kotlinx.coroutines.withContext(Dispatchers.IO) { fileManager.workspaceDeploymentScope() } != draft.scope) {
                        // A disconnected root is deferred, never redirected to another root.
                        if (draft.error != "Waiting for original Mods storage")
                            dataStore.failDeployment(draft.token, "Waiting for original Mods storage")
                        break
                    }
                    val gameRunning = try {
                        !com.sdvsync.BuildConfig.CBNX_LAB && kotlinx.coroutines.withContext(Dispatchers.IO) {
                            fileManager.installation.observeGameSession(context) == GameSessionObservation.RUNNING
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (_: Exception) { false }
                    if (gameRunning) {
                        if (draft.error != "Waiting for game to close") dataStore.failDeployment(draft.token, "Waiting for game to close")
                        break
                    }
                    _state.update { it.copy(membershipApplying = true, isApplyingBulkSelection = true) }
                    try {
                        val review = kotlinx.coroutines.withContext(Dispatchers.IO) {
                            fileManager.requireDirectMutationAllowed()
                            val source = selected.profiles.single { it.id == draft.desired.profileId }
                            val desired = draft.desired.ids(selected.profiles)
                            val (plan, current) = fileManager.previewWorkspaceDeployment(source, desired, draft.scope)
                            check(plan.canSwitch) { plan.preview.blockers.joinToString("; ") { it.message }.ifBlank { "Folder identities block deployment" } }
                            if (draft.desired.profileId != selected.activeId && plan.membershipErrors.isNotEmpty()) {
                                error(plan.membershipErrors.entries.joinToString("; ") { "${it.key}: ${it.value}" })
                            }
                            val closure = com.sdvsync.mods.RequiredDependencyGraph(current).resolve(desired.associateWith { true }, targetOnly = true)
                            WorkspaceProfileReview(source, plan, selected.activeId, observed = current, deployment = draft,
                                logicalIds = desired + closure.changes.filterValues { it }.keys + closure.unchangedPrerequisites)
                        }
                        val count = LocalLibraryTrace.async("CBUX08:physicalDeployment") { applyWorkspaceProfile(review, stopped = true) }
                        kotlinx.coroutines.withContext(Dispatchers.Default) {
                            reconcileInventoryChange(fileManager.inventoryChanges.value)
                            ensureLocalInventory()
                        }
                        val failures = review.plan.membershipErrors
                        if (failures.isNotEmpty()) dataStore.failDeployment(draft.token, failures.entries.joinToString("; ") { "${it.key}: ${it.value}" }, failures)
                        val latest = dataStore.profileSelection.first()
                        if (latest.deployment?.token == draft.token || latest.deployment == null) {
                            _state.update { it.copy(membershipErrors = failures.mapValues { (id, message) ->
                                (id in draft.desired.ids(selected.profiles)) to message
                            }, profileMessage = if (failures.isEmpty()) "$count mod folder(s) changed" else "${failures.size} mod(s) need attention") }
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                    catch (failure: Exception) {
                        val running = try {
                            !com.sdvsync.BuildConfig.CBNX_LAB && kotlinx.coroutines.withContext(Dispatchers.IO) {
                                fileManager.installation.observeGameSession(context) == GameSessionObservation.RUNNING
                            }
                        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                        catch (_: Exception) { false }
                        val sameScope = kotlinx.coroutines.withContext(Dispatchers.IO) { fileManager.workspaceDeploymentScope() } == draft.scope
                        val message = if (running) "Waiting for game to close" else if (!sameScope)
                            "Waiting for original Mods storage" else failure.message ?: "Deployment failed"
                        dataStore.failDeployment(draft.token, message)
                        if (dataStore.profileSelection.first().deployment?.token == draft.token)
                            _state.update { it.copy(profileMessage = message) }
                    } finally {
                        _state.update { it.copy(membershipApplying = false, isApplyingBulkSelection = false) }
                    }
                    // Stop on this generation's error, but do not suppress a newer gesture.
                    val now = dataStore.profileSelection.first().deployment
                    if (now == null || now.token == draft.token) break
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) {
                AppLogger.e(TAG, "Deployment state unavailable", failure)
                _state.update { it.copy(profileMessage = "Deployment state unavailable: ${failure.message}") }
            }
        }
    }

    suspend fun applyWorkspaceProfile(review: WorkspaceProfileReview, stopped: Boolean): Int =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            check(!RootWorkspaceStore.observe(context).value.enabled) { "Switch to stock storage before physical deployment" }
            workspaceProfileLock.withLock {
                workspaceProfileActive.value = true
                try {
                    val selection = dataStore.ensureDefaultProfile()
                    check(!selection.pending && selection.activeId == review.activeId)
                    check(selection.profiles.singleOrNull { it.id == review.source.id } == review.source)
                    val plan = review.plan
                    check(review.deployment == null || review.deployment.scope == fileManager.verifiedInventoryScope()) { "Mods storage changed" }
                    check(plan.canSwitch)
                    val (current, revision) = review.observed?.let { it to plan.displayRevision }
                        ?: synchronized(fileManager) { fileManager.observeProfileInventory() to fileManager.inventoryChanges.value.revision }
                    val before = ModCompatibility.fingerprint(current)
                    check(before == plan.preview.fingerprint) { "Loadout changed; review again" }
                    val after = AdvancedLoadoutPolicy.afterFingerprint(current, plan.preview)
                    val observation = if (com.sdvsync.BuildConfig.CBNX_LAB) GameSessionObservation.UNKNOWN
                        else fileManager.installation.observeGameSession(context)
                    check(com.sdvsync.mods.ModOrganization.permitsReviewedWrite(stopped, observation)) { "Fully close the game before changing mods" }
                    val target = review.source.copy(enabledModIds = review.logicalIds ?: (plan.target.enabledModIds + review.retainedMissingIds), modifiedAt = System.currentTimeMillis())
                    try {
                        dataStore.beginWorkspaceProfileTransition(review.source, target, before, after, review.deployment, plan.membershipErrors.isEmpty())
                        val (count, postimage) = fileManager.switchReviewedLoadoutWithInventory(plan, stopped, observation, current, revision)
                        val actual = ModCompatibility.fingerprint(postimage)
                        check(actual == after) { "Profile postimage changed; inspect recovery" }
                        // A cancelled UI must not leave a successfully committed switch pending.
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            dataStore.reconcileWorkspaceProfileTransition(actual, review.deployment?.scope)
                        }
                        count
                    } catch (failure: Exception) {
                        // A true interruption still requires fresh recovery evidence. Never clear an
                        // intent on a guessed outcome, or let cancellation skip reconciliation.
                        kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                            try {
                                val pending = dataStore.profileSelection.first()
                                if (pending.pending) reconcilePendingProfile(pending)
                            } catch (recovery: Exception) {
                                AppLogger.e(TAG, "Profile transition recovery remains pending", recovery)
                            }
                        }
                        throw failure
                    }
                } finally { workspaceProfileActive.value = false }
            }
        }

    suspend fun createWorkspaceProfile(name: String, copyFrom: ModProfile? = null): ModProfile =
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val root = RootWorkspaceStore.observe(context).value
            val ids = copyFrom?.let { if (root.enabled) root.membership[it.id] ?: it.enabledModIds else it.enabledModIds }.orEmpty()
            val profile = ModProfile(PortableProfileCodec.checkedName(name), ids)
            if (copyFrom == null) dataStore.saveProfile(profile)
            else dataStore.duplicateProfile(copyFrom, profile)
            profile
        }

    suspend fun deleteWorkspaceProfile(profile: ModProfile) {
        val selected = dataStore.profileSelection.first()
        if (selected.activeId == profile.id) {
            check(!RootWorkspaceStore.observe(context).value.enabled) { "Switch to stock storage before deleting its active profile" }
            val scope = requireNotNull(fileManager.verifiedInventoryScope()) { "Refresh local inventory first" }
            dataStore.stageActiveProfileDeletion(profile, scope)
            startDeploymentWorker()
        } else deleteAdvancedLoadout(profile)
    }

    suspend fun renameWorkspaceProfile(profile: ModProfile, title: String) =
        kotlinx.coroutines.withContext(Dispatchers.IO) { dataStore.renameWorkspaceProfile(profile, title) }

    suspend fun setAutoEnableNewMods(enabled: Boolean) = kotlinx.coroutines.withContext(Dispatchers.IO) {
        ProfileInstallPreference.setAutoEnable(context, enabled)
        _state.update { it.copy(autoEnableNewMods = enabled) }
        // Existing archive approvals remain byte/path-bound; regenerate any open review.
        if (_state.value.hasPendingReview) refreshSafetyState()
    }

    fun saveCurrentAsProfile(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val installed = fileManager.observeProfileInventory().filter { it.enabled }
                val ids = installed.map { PortableProfileCodec.canonicalId(it.manifest.uniqueID) }.toSet()
                require(ids.size == installed.size) { "Duplicate enabled mod identity" }
                val label = PortableProfileCodec.checkedName(name)
                val prior = dataStore.getProfiles().firstOrNull {
                    it.name.equals(label, ignoreCase = true)
                }
                // Keep the existing UUID, notes and other metadata when resaving
                // the current loadout under an existing name (the pre-M25 behavior).
                // A protected profile is never silently replaced.
                require(prior?.isProtected != true) { "Protected profile" }
                val profile = prior?.copy(enabledModIds = ids,
                    modifiedAt = System.currentTimeMillis()) ?: ModProfile(label, ids)
                dataStore.saveProfile(profile)
                _state.update { it.copy(profileMessage = "Profile saved") }
                loadProfiles()
            } catch (e: Exception) {
                _state.update { it.copy(profileMessage = "Profile not saved; check name or stored data") }
            }
        }
    }

    fun exportPortableProfile(profile: ModProfile, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val successful = runCatching {
                val item = dataStore.getProfiles().single { it.id == profile.id }
                val payload = PortableProfileCodec.export(item)
                val output = requireNotNull(context.contentResolver.openOutputStream(uri, "w"))
                output.use { it.write(payload) }
            }.isSuccess
            _state.update { it.copy(profileMessage = if (successful)
                "Profile exported (metadata only)" else "Profile export failed") }
        }
    }

    fun previewPortableImport(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val input = requireNotNull(context.contentResolver.openInputStream(uri))
                val imported = PortableProfileCodec.import(input)
                val installed = _state.value.installedMods
                val installedIds = installed.map {
                    PortableProfileCodec.canonicalId(it.manifest.uniqueID)
                }.toSet()
                val missing = imported.enabledModIds.filter { it !in installedIds }.sorted()
                val preview = ModCompatibility.preview(installed, imported)
                val existing = dataStore.getProfiles().any {
                    it.name.equals(imported.name, ignoreCase = true)
                }
                if (!existing && !imported.name.equals("Default", true)) {
                    saveAdvancedImported(imported, imported.name)
                    _state.update { it.copy(profileMessage = "Profile imported; no mods changed", pendingPortableProfile = null) }
                    return@launch
                }
                _state.update { it.copy(
                    pendingPortableProfile = PortableProfileReview(
                        imported, missing, preview.blockers.map { issue -> issue.message }.take(12),
                        preview.steps.size, preview.fingerprint, existing
                    ), profileMessage = null
                ) }
            } catch (e: Exception) {
                _state.update { it.copy(pendingPortableProfile = null,
                    profileMessage = "Profile import refused: invalid or unreadable JSON") }
            }
        }
    }

    fun dismissPortableImport() {
        _state.update { it.copy(pendingPortableProfile = null) }
    }

    /** Saving a portable file never switches a profile, downloads or renames files. */
    fun savePortableImport(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val preview = _state.value.pendingPortableProfile ?: return@launch
            try {
                require(ModCompatibility.fingerprint(_state.value.installedMods) ==
                    preview.inventoryFingerprint) { "Stale import preview" }
                val safeName = PortableProfileCodec.checkedName(name)
                val profile = preview.profile.copy(
                    id = UUID.randomUUID().toString(), name = safeName,
                    modifiedAt = System.currentTimeMillis(), isProtected = false
                )
                dataStore.saveProfile(profile)
                _state.update { it.copy(pendingPortableProfile = null,
                    profileMessage = "Profile metadata imported; no mods were changed") }
                loadProfiles()
            } catch (e: Exception) {
                _state.update { it.copy(profileMessage =
                    "Profile not imported: duplicate name, invalid data or changed inventory") }
            }
        }
    }

    fun saveProfileNote(profile: ModProfile, uniqueId: String, note: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val id = PortableProfileCodec.canonicalId(uniqueId.trim())
                require(note.length <= 1200 && '\u0000' !in note)
                val current = dataStore.getProfiles().single { it.id == profile.id }
                require(!current.isProtected) { "Protected" }
                val updatedNotes = current.notes.toMutableMap()
                if (note.isBlank()) updatedNotes.remove(id) else updatedNotes[id] = note
                dataStore.saveProfile(current.copy(notes = updatedNotes,
                    modifiedAt = System.currentTimeMillis()))
                _state.update { it.copy(profileMessage = "Profile note saved") }
                loadProfiles()
            } catch (e: Exception) {
                _state.update { it.copy(profileMessage = "Profile note not saved") }
            }
        }
    }

    fun previewProfile(profile: ModProfile): ModProfilePreview =
        ModCompatibility.preview(_state.value.installedMods, profile)

    fun applyProfile(profile: ModProfile, plan: LoadoutPlan, stopped: Boolean) {
        if (RootWorkspaceStore.observe(context).value.enabled) { _state.update { it.copy(profileMessage = "Switch to stock storage before physical deployment") }; return }
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(isApplyingProfile = true) }
            try {
                val count = switchAdvancedLoadout(plan, stopped)
                _state.update { it.copy(isApplyingProfile = false,
                    profileMessage = "Profile \"${profile.name}\" applied ($count changes)") }
                ensureLocalInventory()
            } catch (e: Exception) {
                AppLogger.e(TAG, "Failed to apply profile", e)
                _state.update { it.copy(isApplyingProfile = false,
                    profileMessage = "Profile not applied: ${e.message ?: "review required"}") }
                ensureLocalInventory()
            }
        }
    }

    fun deleteProfile(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                dataStore.deleteProfile(name)
                loadProfiles()
            } catch (e: Exception) {
                _state.update { it.copy(profileMessage = "Profile deletion refused") }
            }
        }
    }

    fun clearProfileMessage() {
        _state.update { it.copy(profileMessage = null) }
    }

    private fun projectionInputs(state: ModManagerState) = listOf(
        state.installedMods, state.pendingMembership, state.rootWorkspace, state.rootProfile, state.updates, state.compatibilityIssues, state.filter,
        state.folderGrouping, state.folderScope, state.physicalCategories, state.folderExpansion,
        state.searchQuery, state.searchFields, state.updatableOnly, state.groupMode, state.sortOrder, state.sortReversed, state.groupBySort,
        state.recordedInstallDates.takeIf { state.sortOrder == ModSortOrder.INSTALLED }, state.error
    )

    @Synchronized
    private fun updateDisplayedMods() {
        val generation = projectionGeneration.incrementAndGet()
        projectionJob?.cancel()
        _state.update { it.copy(projectionPending = true) }
        val state = _state.value
        projectionJob = viewModelScope.launch(Dispatchers.Default) {
            if (generation != projectionGeneration.get()) return@launch

            val context = kotlinx.coroutines.currentCoroutineContext()
            val result = try {
                android.os.Trace.beginSection("CBUX08:libraryProjection")
                try { LocalLibraryProjection.project(state) { context.ensureActive() } }
                finally { android.os.Trace.endSection() }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                AppLogger.e(TAG, "Local library projection failed", failure)
                _state.update { current ->
                    if (generation == projectionGeneration.get() && projectionInputs(current) == projectionInputs(state))
                        current.copy(projectionPending = false, displayedMods = emptyList(),
                            folderProjection = LocalFolderProjection(), sectionStarts = emptyMap(),
                            profileMessage = "Local list could not be projected; refresh to retry")
                    else current
                }
                return@launch
            }
            val selectableIds = result.selectableIds
            _state.update { current ->
                if (generation != projectionGeneration.get() || projectionInputs(current) != projectionInputs(state)) current
                else {
                    val remainingSelected = current.selectedModIds.intersect(selectableIds)
                    current.copy(displayedMods = result.mods, folderProjection = result.folderProjection, sectionStarts = result.sectionStarts, projectionPending = false, selectedModIds = remainingSelected,
                        pendingMembership = if (current.deployment == null && !current.isApplyingBulkSelection) emptyMap() else current.pendingMembership,
                        bulkPreview = if (remainingSelected != current.selectedModIds) null else current.bulkPreview)
                }
            }
        }
    }
}
