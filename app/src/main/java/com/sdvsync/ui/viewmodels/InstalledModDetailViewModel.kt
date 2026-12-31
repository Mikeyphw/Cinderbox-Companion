package com.sdvsync.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sdvsync.logging.AppLogger
import com.sdvsync.mods.ModCompatibility
import com.sdvsync.mods.ModCompatibilityIssue
import com.sdvsync.mods.ModDataStore
import com.sdvsync.mods.ModUpdateInsight
import com.sdvsync.mods.ModUpdateObservation
import com.sdvsync.mods.ModFileManager
import com.sdvsync.mods.ModMetadata
import com.sdvsync.mods.api.NexusModSource
import com.sdvsync.mods.api.SmapiUpdateChecker
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModUpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class InstalledModDetailState(
    val mod: InstalledMod? = null,
    val compatibilityIssues: List<ModCompatibilityIssue> = emptyList(),
    val isLoading: Boolean = true,
    val showRemoveDialog: Boolean = false,
    val removed: Boolean = false,
    val backupMode: Boolean = false,
    val backupMessage: String? = null,
    val removalReview: ModFileManager.RemovalReview? = null,
    val removalBusy: Boolean = false,
    val removalError: String? = null,
    val loadError: String? = null,
    val updateInfo: ModUpdateInfo? = null,
    val metadata: ModMetadata? = null,
    val offlineMetadata: com.sdvsync.mods.OfflineBatchCatalog.Info? = null,
    val isCheckingUpdate: Boolean = false,
    val observation: ModUpdateObservation? = null,
    val lastCheckMs: Long = 0L,
    val updateCheckError: String? = null
)

class InstalledModDetailViewModel(
    private val fileManager: ModFileManager,
    private val dataStore: ModDataStore,
    private val updateChecker: SmapiUpdateChecker,
    private val nexusSource: NexusModSource,
    private val uniqueId: String
) : ViewModel() {

    companion object {
        private const val TAG = "InstalledModDetailVM"
    }

    private val _state = MutableStateFlow(InstalledModDetailState())
    val state: StateFlow<InstalledModDetailState> = _state.asStateFlow()

    init {
        loadMod(preferCache = true)
    }

    fun refreshAfterMembership() { if (!_state.value.isLoading && !_state.value.removalBusy) loadMod(preferCache = true) }

    fun refresh() { if (!_state.value.isLoading && !_state.value.removalBusy) loadMod() }

    private fun loadMod(preferCache: Boolean = false) {
        _state.update { it.copy(isLoading = true, loadError = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val mods = try { (if (preferCache) fileManager.cachedDisplayInventory()?.mods else null)
                ?: fileManager.listInstalledModsForDisplay() }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) {
                _state.update { it.copy(isLoading = false, loadError = e.message ?: "Storage unavailable") }
                return@launch
            }
            val matches = mods.filter { it.manifest.uniqueID.equals(uniqueId, ignoreCase = true) }
            val mod = matches.singleOrNull()
            val loadError = when {
                matches.size > 1 -> "Duplicate UniqueID; inspect mod health before changing folders."
                mod == null -> "Mod not found"
                else -> null
            }
            val issues = ModCompatibility.audit(mods).filter { it.uniqueId.equals(uniqueId, ignoreCase = true) }
            // A missing or unreadable cache must not hide a valid local manifest.
            _state.update { it.copy(mod = mod, loadError = loadError, compatibilityIssues = issues,
                metadata = null, offlineMetadata = mod?.let { fileManager.offlineBatchMetadata(it.manifest) }, updateInfo = null, observation = null, lastCheckMs = 0, updateCheckError = null) }
            try {
            val metadata = dataStore.getModMetadata(uniqueId)
            val updateCache = dataStore.getUpdateCache()
            val updateInfo = updateCache.values.firstOrNull {
                it.uniqueID.equals(uniqueId, ignoreCase = true) &&
                    it.installedVersion == mod?.manifest?.version
            }
            val observations = dataStore.getUpdateObservations()
            val observation = mod?.let {
                ModUpdateInsight.observationFor(it.manifest.uniqueID, it.manifest.version, observations)
            }
            val lastCheck = dataStore.getLastUpdateCheck()
            _state.update {
                it.copy(mod = mod, isLoading = false, loadError = loadError, metadata = metadata,
                    updateInfo = updateInfo, observation = observation, lastCheckMs = lastCheck)
            }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) {
                _state.update { it.copy(isLoading = false, updateCheckError = "Cached update metadata unavailable") }
            }
        }
    }

    fun showRemoveDialog() {
        if (!_state.value.removalBusy && _state.value.mod != null)
            _state.update { it.copy(showRemoveDialog = true, removalError = null, backupMode = false) }
    }

    fun showBackupDialog() = executeSnapshotAction(true)

    fun dismissRemoveDialog() {
        if (!_state.value.removalBusy) _state.update { it.copy(showRemoveDialog = false, removalReview = null) }
    }

    fun confirmBackup(stopped: Boolean) { if (stopped) executeSnapshotAction(true) }

    fun confirmRemove(stopped: Boolean) {
        if (stopped && _state.value.showRemoveDialog) executeSnapshotAction(false)
    }

    private fun executeSnapshotAction(backup: Boolean) {
        val mod = _state.value.mod ?: return
        if (_state.value.removalBusy) return
        _state.update { it.copy(backupMode = backup, removalBusy = true, showRemoveDialog = false,
            removalError = null, backupMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                fileManager.requireDirectMutationAllowed()
                val review = fileManager.previewRemoval(mod.folderName, mod.manifest.uniqueID)
                check(review.version == mod.manifest.version) { "Mod changed; refresh details" }
                if (backup) {
                    val snapshot = fileManager.createReviewedSnapshot(review, true)
                    _state.update { it.copy(backupMessage = "Backup retained: ${snapshot.id.take(8)}") }
                } else {
                    fileManager.requireDirectMutationAllowed()
                    check(fileManager.removeReviewed(review, true))
                    runCatching { dataStore.removeModMetadata(review.uniqueId) }
                    _state.update { it.copy(removed = true) }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (e: Exception) { _state.update { it.copy(removalError = e.message ?: "Mod action failed") } }
            finally { _state.update { it.copy(removalBusy = false) } }
        }
    }

    fun checkForUpdate() {
        val displayed = _state.value.mod ?: return
        if (_state.value.isCheckingUpdate) return
        _state.update { it.copy(isCheckingUpdate = true) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val mod = fileManager.observeInstalledModsForUpdate().singleOrNull {
                    it.manifest.uniqueID.equals(displayed.manifest.uniqueID, true)
                } ?: error("Installed mod missing or ambiguous")
                check(mod.manifest.version == displayed.manifest.version) { "Installed version changed; refresh details" }
                val result = updateChecker.checkDetailed(listOf(mod), fileManager.updateRuntimeContext())
                var info = result.updates[mod.manifest.uniqueID]
                val observation = ModUpdateInsight.observationFor(
                    mod.manifest.uniqueID, mod.manifest.version, result.observations)

                // Fetch changelog from Nexus if source is a Nexus update key
                if (info != null && info.source.startsWith("Nexus:", ignoreCase = true)) {
                    val nexusModId = info.source.removePrefix("Nexus:").removePrefix("nexus:").trim()
                    try {
                        val files = nexusSource.getModFiles(nexusModId)
                        // Find file matching latest version, fall back to most recent primary file
                        val matchingFile = files.find {
                            it.modVersion == info!!.latestVersion || it.fileVersion == info!!.latestVersion
                        }
                        if (matchingFile?.changelogHtml != null) {
                            info = info.copy(changelogHtml = matchingFile.changelogHtml)
                        }
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "Failed to fetch Nexus changelog for mod $nexusModId", e)
                    }
                }

                _state.update { it.copy(updateInfo = info, observation = observation,
                    lastCheckMs = result.checkedAtMs, updateCheckError = null,
                    isCheckingUpdate = false) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                _state.update { it.copy(isCheckingUpdate = false) }
                throw cancelled
            } catch (e: Exception) {
                AppLogger.e(TAG, "Update check failed", e)
                _state.update { it.copy(isCheckingUpdate = false,
                    updateCheckError = if (e is com.sdvsync.mods.api.SmapiRuntimeUnavailable) e.message
                        else "Update check unavailable; previous status retained") }
            }
        }
    }
}
