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
import com.sdvsync.sync.SyncConflictWitness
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
    val showStoragePermissionPrompt: Boolean = false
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
    /** The selected direction is the command. A force operation is only possible
     * for the exact conflict that was displayed to the user. */
    fun requestSync(saveFolderName: String, direction: SyncPreviewDirection,
        engine: SyncEngine = syncEngine) = startSync(saveFolderName, direction, engine, null)

    fun resolveConflict(saveFolderName: String, direction: SyncPreviewDirection, shown: SyncResult.NeedsConflictResolution) {
        val current = _state.value
        if (current.lastSaveFolderName != saveFolderName || current.result != shown || shown.witness == null) return
        startSync(saveFolderName, direction, syncEngine, shown.witness)
    }

    private fun startSync(folder: String, direction: SyncPreviewDirection, engine: SyncEngine,
        conflict: SyncConflictWitness?) {
        if (_state.value.isSyncing) return
        val operation = if (direction == SyncPreviewDirection.PULL) SyncOperation.PULL else SyncOperation.PUSH
        if (fileAccessDetector.needsStoragePermission()) {
            _state.update { it.copy(lastOperation = operation, lastSaveFolderName = folder,
                showStoragePermissionPrompt = true, result = null) }
            return
        }
        // Claim synchronously so rapid taps cannot launch two syncs.
        _state.update { it.copy(isSyncing = true, result = null, progressMessage = "Checking save files…",
            lastOperation = operation, lastSaveFolderName = folder, isStagingMode = saveFileManager.isStaging) }
        viewModelScope.launch {
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.SYNC_TRANSFER)
            try {
                val result = engine.executeRequestedSync(folder, direction, force = conflict != null,
                    conflict = conflict) { message -> _state.update { it.copy(progressMessage = message) } }
                recordSyncResult(direction, result)
                _state.update { it.copy(result = result) }
                if (result is SyncResult.Success) captureModAssociation(folder)
                val message = when (result) {
                    is SyncResult.Success -> result.message
                    is SyncResult.Error -> result.message
                    is SyncResult.NeedsConflictResolution -> context.getString(R.string.sync_conflict_detected)
                }
                historyStore.addEntry(folder, direction.name.lowercase(java.util.Locale.ROOT),
                    result is SyncResult.Success, message)
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) {
                AppLogger.w(TAG, "Sync outcome bookkeeping failed", failure)
                // Do not replace a committed result with a bookkeeping failure.
                _state.update { if (it.result != null) it else it.copy(result = SyncResult.Error("Sync stopped; check operation history")) }
            } finally {
                _state.update { it.copy(isSyncing = false) }
                activity.close()
            }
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
            SyncOperation.PULL -> requestSync(folder, SyncPreviewDirection.PULL)
            SyncOperation.PUSH -> requestSync(folder, SyncPreviewDirection.PUSH)
            null -> Unit
        }
    }

    fun forceSync() {
        val current = _state.value
        val folder = current.lastSaveFolderName ?: return
        val conflict = current.result as? SyncResult.NeedsConflictResolution ?: return
        when (current.lastOperation) {
            SyncOperation.PULL -> resolveConflict(folder, SyncPreviewDirection.PULL, conflict)
            SyncOperation.PUSH -> resolveConflict(folder, SyncPreviewDirection.PUSH, conflict)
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
            SyncOperation.PULL -> requestSync(folder, SyncPreviewDirection.PULL, engine = freshEngine)
            SyncOperation.PUSH -> requestSync(folder, SyncPreviewDirection.PUSH, engine = freshEngine)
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
                val currentMods = modFileManager.observeInstalledModsForCatalog()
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
                val currentMods = modFileManager.observeInstalledModsForCatalog()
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
