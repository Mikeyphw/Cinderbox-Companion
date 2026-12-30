package com.sdvsync.ui.viewmodels

import com.sdvsync.diagnostics.WorkspaceActivity
import com.sdvsync.diagnostics.WorkspaceActivityKind
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sdvsync.R
import com.sdvsync.fileaccess.FileAccessDetector
import com.sdvsync.fileaccess.SAFFileAccess
import com.sdvsync.logging.AppLogger
import com.sdvsync.mods.ModDataStore
import com.sdvsync.mods.ModFileManager
import com.sdvsync.mods.models.AssociatedMod
import com.sdvsync.mods.models.SaveModAssociation
import com.sdvsync.saves.SaveBundleManager
import com.sdvsync.saves.SaveFileManager
import com.sdvsync.saves.SaveValidator
import com.sdvsync.saves.ValidationResult
import com.sdvsync.sync.SyncEngine
import com.sdvsync.sync.SyncHistoryStore
import com.sdvsync.sync.SyncResult
import com.sdvsync.sync.SyncChangePreview
import com.sdvsync.sync.SyncPreviewDirection
import com.sdvsync.diagnostics.SyncOperationDiagnostics
import com.sdvsync.diagnostics.SyncTelemetryDirection
import com.sdvsync.diagnostics.SyncTelemetryOutcome
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

data class ModMismatchInfo(val missingMods: List<AssociatedMod>, val extraMods: List<String>, val lastSyncTime: Long)

enum class SyncOperation { PULL, PUSH }

data class SyncDetailState(
    val isSyncing: Boolean = false,
    val progressMessage: String = "",
    val result: SyncResult? = null,
    val isStagingMode: Boolean = false,
    val healthCheck: ValidationResult? = null,
    val isCheckingHealth: Boolean = false,
    val modMismatch: ModMismatchInfo? = null,
    val isExporting: Boolean = false,
    val exportFile: File? = null,
    val exportError: String? = null,
    val lastOperation: SyncOperation? = null,
    val lastSaveFolderName: String? = null,
    val showStoragePermissionPrompt: Boolean = false,
    val isPreviewLoading: Boolean = false,
    val pendingPreview: SyncChangePreview? = null,
    val previewError: String? = null
)

class SyncDetailViewModel(
    private val context: Context,
    private val syncEngine: SyncEngine,
    private val historyStore: SyncHistoryStore,
    private val saveFileManager: SaveFileManager,
    private val saveValidator: SaveValidator,
    private val modFileManager: ModFileManager,
    private val modDataStore: ModDataStore,
    private val bundleManager: SaveBundleManager,
    private val fileAccessDetector: FileAccessDetector
) : ViewModel(),
    KoinComponent {

    companion object {
        private const val TAG = "SyncDetailVM"
    }

    private val _state = MutableStateFlow(SyncDetailState(isStagingMode = saveFileManager.isStaging))
    val state: StateFlow<SyncDetailState> = _state.asStateFlow()
    private var reviewedEngine: SyncEngine = syncEngine

    fun pullSave(saveFolderName: String, force: Boolean = false, engine: SyncEngine = syncEngine,
                 approvedPreview: SyncChangePreview? = null) {
        if (fileAccessDetector.needsStoragePermission()) {
            _state.update {
                it.copy(
                    lastOperation = SyncOperation.PULL,
                    lastSaveFolderName = saveFolderName,
                    showStoragePermissionPrompt = true
                )
            }
            return
        }
        viewModelScope.launch {
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.SYNC_TRANSFER)
            try {
                _state.value = SyncDetailState(
                    isSyncing = true,
                    isStagingMode = saveFileManager.isStaging,
                    lastOperation = SyncOperation.PULL,
                    lastSaveFolderName = saveFolderName
                )

                val progress: (String) -> Unit = { msg ->
                    _state.update { it.copy(progressMessage = msg) }
                }
                val result = if (approvedPreview != null) {
                    engine.executeReviewedSync(approvedPreview, progress)
                } else engine.pullSave(saveFolderName, force, progress)
                recordSyncResult(SyncPreviewDirection.PULL, result)

                _state.update { it.copy(isSyncing = false, result = result) }

                if (result is SyncResult.Success) {
                    captureModAssociation(saveFolderName)
                }

                val success = result is SyncResult.Success
                val message = when (result) {
                    is SyncResult.Success -> result.message
                    is SyncResult.Error -> result.message
                    is SyncResult.NeedsConflictResolution -> context.getString(R.string.sync_conflict_detected)
                }
                historyStore.addEntry(saveFolderName, "pull", success, message)
            } finally { activity.close() }
        }
    }

    fun pushSave(saveFolderName: String, force: Boolean = false, engine: SyncEngine = syncEngine,
                 approvedPreview: SyncChangePreview? = null) {
        if (fileAccessDetector.needsStoragePermission()) {
            _state.update {
                it.copy(
                    lastOperation = SyncOperation.PUSH,
                    lastSaveFolderName = saveFolderName,
                    showStoragePermissionPrompt = true
                )
            }
            return
        }
        viewModelScope.launch {
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.SYNC_TRANSFER)
            try {
                _state.value = SyncDetailState(
                    isSyncing = true,
                    isStagingMode = saveFileManager.isStaging,
                    lastOperation = SyncOperation.PUSH,
                    lastSaveFolderName = saveFolderName
                )

                val progress: (String) -> Unit = { msg ->
                    _state.update { it.copy(progressMessage = msg) }
                }
                val result = if (approvedPreview != null) {
                    engine.executeReviewedSync(approvedPreview, progress)
                } else engine.pushSave(saveFolderName, force, progress)
                recordSyncResult(SyncPreviewDirection.PUSH, result)

                _state.update { it.copy(isSyncing = false, result = result) }

                if (result is SyncResult.Success) {
                    captureModAssociation(saveFolderName)
                }

                val success = result is SyncResult.Success
                val message = when (result) {
                    is SyncResult.Success -> result.message
                    is SyncResult.Error -> result.message
                    is SyncResult.NeedsConflictResolution -> context.getString(R.string.sync_conflict_detected)
                }
                historyStore.addEntry(saveFolderName, "push", success, message)
            } finally { activity.close() }
        }
    }

    /** Preview every manually initiated sync, including retries and forced conflict resolutions. */
    fun requestSyncPreview(saveFolderName: String, direction: SyncPreviewDirection,
                           force: Boolean = false, engine: SyncEngine = syncEngine) {
        if (_state.value.isSyncing || _state.value.isPreviewLoading) return
        if (fileAccessDetector.needsStoragePermission()) {
            _state.update { it.copy(lastOperation = if (direction == SyncPreviewDirection.PULL)
                SyncOperation.PULL else SyncOperation.PUSH,
                lastSaveFolderName = saveFolderName, showStoragePermissionPrompt = true) }
            return
        }
        reviewedEngine = engine
        _state.update { it.copy(pendingPreview = null, previewError = null,
            isPreviewLoading = true, result = null,
            lastOperation = if (direction == SyncPreviewDirection.PULL) SyncOperation.PULL else SyncOperation.PUSH,
            lastSaveFolderName = saveFolderName) }
        viewModelScope.launch {
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.SYNC_PREVIEW)
            try {
                try {
                    val preview = engine.previewChanges(saveFolderName, direction, force)
                    _state.update { it.copy(isPreviewLoading = false, pendingPreview = preview) }
                    // The selected direction is the command authorization; keep the exact
                    // preimage recheck and engine conflict result, without a second click.
                    approveSyncPreview()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLogger.w(TAG, "Sync preview unavailable", e)
                    _state.update { it.copy(isPreviewLoading = false,
                        previewError = "Cannot validate sync. Nothing was changed.") }
                }
            } finally { activity.close() }
        }
    }

    fun discardSyncPreview() {
        _state.update { it.copy(pendingPreview = null, previewError = null) }
    }

    fun approveSyncPreview() {
        if (_state.value.isSyncing || _state.value.isPreviewLoading) return
        val preview = _state.value.pendingPreview ?: return
        _state.update { it.copy(pendingPreview = null) }
        when (preview.direction) {
            SyncPreviewDirection.PULL -> pullSave(preview.saveFolder, preview.force, reviewedEngine,
                approvedPreview = preview)
            SyncPreviewDirection.PUSH -> pushSave(preview.saveFolder, preview.force, reviewedEngine,
                approvedPreview = preview)
        }
    }

    private fun recordSyncResult(direction: SyncPreviewDirection, result: SyncResult) {
        val type = if (direction == SyncPreviewDirection.PULL) SyncTelemetryDirection.PULL else SyncTelemetryDirection.PUSH
        when (result) {
            is SyncResult.Success -> SyncOperationDiagnostics.record(type, SyncTelemetryOutcome.SUCCESS)
            is SyncResult.NeedsConflictResolution -> SyncOperationDiagnostics.record(type, SyncTelemetryOutcome.CONFLICT)
            is SyncResult.Error -> SyncOperationDiagnostics.record(type, SyncTelemetryOutcome.ERROR, result.category.name)
        }
    }

    fun retrySync() {
        if (_state.value.isSyncing) return
        val folder = _state.value.lastSaveFolderName ?: return
        when (_state.value.lastOperation) {
            SyncOperation.PULL -> requestSyncPreview(folder, SyncPreviewDirection.PULL)
            SyncOperation.PUSH -> requestSyncPreview(folder, SyncPreviewDirection.PUSH)
            null -> Unit
        }
    }

    fun forceSync() {
        if (_state.value.isSyncing) return
        val folder = _state.value.lastSaveFolderName ?: return
        when (_state.value.lastOperation) {
            SyncOperation.PULL -> requestSyncPreview(folder, SyncPreviewDirection.PULL, force = true)
            SyncOperation.PUSH -> requestSyncPreview(folder, SyncPreviewDirection.PUSH, force = true)
            null -> Unit
        }
    }

    fun switchToCinderbox() {
        if (_state.value.isSyncing) return
        if (fileAccessDetector.needsStoragePermission(cinderboxMode = true)) {
            _state.update { it.copy(showStoragePermissionPrompt = true) }
            return
        }
        fileAccessDetector.setCinderboxMode(true)
        AppLogger.d(TAG, "Switched to Cinderbox mode, retrying with fresh SyncEngine")
        retrySyncWithFreshEngine()
    }

    fun onStoragePermissionResult() {
        _state.update { it.copy(showStoragePermissionPrompt = false) }
        if (!fileAccessDetector.needsStoragePermission(cinderboxMode = true)) {
            fileAccessDetector.setCinderboxMode(true)
            AppLogger.d(TAG, "Storage permission granted, retrying with fresh SyncEngine")
            retrySyncWithFreshEngine()
        }
    }

    fun dismissStoragePermissionPrompt() {
        _state.update { it.copy(showStoragePermissionPrompt = false) }
    }

    fun onSafDirectorySelected(uri: Uri) {
        if (_state.value.isSyncing) return
        SAFFileAccess.persistUri(context, uri)
        fileAccessDetector.setPreferredStrategy("SAF")
        AppLogger.d(TAG, "SAF directory selected, retrying with fresh SyncEngine")
        retrySyncWithFreshEngine()
    }

    private fun retrySyncWithFreshEngine() {
        val folder = _state.value.lastSaveFolderName ?: return
        val freshEngine: SyncEngine = get()
        when (_state.value.lastOperation) {
            SyncOperation.PULL -> requestSyncPreview(folder, SyncPreviewDirection.PULL, engine = freshEngine)
            SyncOperation.PUSH -> requestSyncPreview(folder, SyncPreviewDirection.PUSH, engine = freshEngine)
            null -> Unit
        }
    }

    fun checkSaveHealth(saveFolderName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(isCheckingHealth = true, healthCheck = null) }
            try {
                val files = saveFileManager.readLocalSave(saveFolderName)
                val mainSaveData = files[saveFolderName]
                val saveGameInfoData = files["SaveGameInfo"]
                val result = saveValidator.deepValidateSaveData(mainSaveData, saveGameInfoData)
                _state.update { it.copy(healthCheck = result, isCheckingHealth = false) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        healthCheck = ValidationResult(
                            valid = false,
                            errors = listOf("Health check failed: ${e.message}")
                        ),
                        isCheckingHealth = false
                    )
                }
            }
        }
    }

    fun loadModAssociation(saveFolderName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val association = modDataStore.getSaveModAssociation(saveFolderName) ?: return@launch
                val currentMods = modFileManager.listInstalledMods()
                    .filter { it.enabled }
                val currentModIds = currentMods.map { it.manifest.uniqueID.lowercase() }.toSet()
                val associatedModIds = association.enabledMods.map { it.uniqueID.lowercase() }.toSet()

                val missingMods = association.enabledMods.filter {
                    it.uniqueID.lowercase() !in currentModIds
                }
                val extraMods = currentMods.filter {
                    it.manifest.uniqueID.lowercase() !in associatedModIds
                }.map { it.manifest.name }

                if (missingMods.isNotEmpty() || extraMods.isNotEmpty()) {
                    _state.update {
                        it.copy(
                            modMismatch = ModMismatchInfo(
                                missingMods = missingMods,
                                extraMods = extraMods,
                                lastSyncTime = association.capturedAt
                            )
                        )
                    }
                } else {
                    _state.update { it.copy(modMismatch = null) }
                }
            } catch (e: Exception) {
                AppLogger.w(TAG, "Failed to load mod association", e)
            }
        }
    }

    private fun captureModAssociation(saveFolderName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val currentMods = modFileManager.listInstalledMods()
                    .filter { it.enabled }
                    .map {
                        AssociatedMod(
                            uniqueID = it.manifest.uniqueID,
                            name = it.manifest.name,
                            version = it.manifest.version
                        )
                    }.toSet()
                modDataStore.setSaveModAssociation(
                    SaveModAssociation(
                        saveFolderName = saveFolderName,
                        enabledMods = currentMods
                    )
                )
                _state.update { it.copy(modMismatch = null) }
                AppLogger.d(TAG, "Captured mod association for $saveFolderName: ${currentMods.size} mods")
            } catch (e: Exception) {
                AppLogger.w(TAG, "Failed to capture mod association", e)
            }
        }
    }

    fun updateModAssociation(saveFolderName: String) {
        captureModAssociation(saveFolderName)
    }

    fun exportSave(saveFolderName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(isExporting = true, exportError = null, exportFile = null) }
            try {
                val file = bundleManager.exportBundle(saveFolderName)
                _state.update { it.copy(isExporting = false, exportFile = file) }
            } catch (e: Exception) {
                AppLogger.e(TAG, "Export failed", e)
                _state.update {
                    it.copy(
                        isExporting = false,
                        exportError = e.message ?: "Export failed"
                    )
                }
            }
        }
    }

    fun clearExportFile() {
        _state.update { it.copy(exportFile = null) }
    }

    fun clearResult() {
        _state.update { it.copy(result = null) }
    }
}
