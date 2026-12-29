package com.sdvsync.ui.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sdvsync.logging.AppLogger
import com.sdvsync.mods.ModDownloadJournal
import com.sdvsync.mods.ModDownloadRecord
import com.sdvsync.mods.NexusDownloadPresentation
import com.sdvsync.mods.ModRequirementsAssessor
import com.sdvsync.mods.ModRequirementsReport
import com.sdvsync.mods.ModDownloadManager
import com.sdvsync.mods.ModFileManager
import com.sdvsync.mods.api.NexusModSource
import com.sdvsync.mods.api.NexusBrowserHandoff
import com.sdvsync.mods.models.ModDownloadProgress
import com.sdvsync.mods.models.RemoteMod
import com.sdvsync.mods.models.RemoteModFile
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ModDetailState(
    val mod: RemoteMod? = null,
    val files: List<RemoteModFile> = emptyList(),
    val fileListError: String? = null,
    val isLoadingFiles: Boolean = true,
    val downloadRecords: List<ModDownloadRecord> = emptyList(),
    val resolvingFileId: String? = null,
    val lastRequestedFileId: String? = null,
    val admissionMessage: String? = null,
    val requirements: ModRequirementsReport? = null,
    val isLoading: Boolean = true,
    val isDownloading: Boolean = false,
    val error: String? = null,
    val downloadProgress: ModDownloadProgress = ModDownloadProgress(),
    val installedUniqueIds: Set<String> = emptySet(),
    val downloadErrorUrl: String? = null
)

class ModDetailViewModel(
    private val nexusSource: NexusModSource,
    private val downloadManager: ModDownloadManager,
    private val fileManager: ModFileManager,
    private val modId: String,
    private val source: String
) : ViewModel() {

    companion object {
        private const val TAG = "ModDetailVM"
    }

    private val downloadLinkRequest = AtomicBoolean(false)
    private val loadingDetails = AtomicBoolean(false)
    private val _state = MutableStateFlow(ModDetailState())
    val state: StateFlow<ModDetailState> = _state.asStateFlow()

    init {
        loadModDetails()
        observeDownloadProgress()
    }

    fun retryDetails() = loadModDetails()

    private fun loadModDetails() {
        if (!loadingDetails.compareAndSet(false, true)) return
        _state.update { it.copy(isLoading = true, isLoadingFiles = true, fileListError = null, files = emptyList(), error = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                check(source == "nexus") { "Unsupported mod source" }
                val mod = nexusSource.getModDetails(modId)
                check(mod.modId == modId && mod.sourceId == source) { "Provider returned a different mod identity" }
                // Publish remote metadata and files before optional local inventory inspection.
                _state.update { it.copy(mod = mod, isLoading = false) }
                val fileList = try { nexusSource.getModFiles(modId) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) {
                        _state.update { it.copy(fileListError = "Provider files unavailable") }
                        emptyList()
                    }
                _state.update { it.copy(files = fileList, isLoadingFiles = false) }
                val inventory = try { fileManager.observeInstalledModsForCatalog() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                _state.update { it.copy(requirements = ModRequirementsAssessor.assess(mod, inventory),
                    installedUniqueIds = inventory.orEmpty().map { m -> m.manifest.uniqueID.lowercase(java.util.Locale.ROOT) }.toSet()) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                AppLogger.e(TAG, "Failed to load mod details", e)
                _state.update { it.copy(mod = null, isLoading = false, isLoadingFiles = false,
                    error = "Nexus mod details unavailable") }
            } finally { loadingDetails.set(false) }
        }
    }

    private fun observeDownloadProgress() {
        viewModelScope.launch(Dispatchers.IO) {
            // Global manager progress has no exact job identity; project the durable journal instead.
            ModDownloadJournal.revision.collect {
                val scoped = downloadManager.recordsForMod(source, modId)
                _state.update { current ->
                    val chosen = current.lastRequestedFileId?.let { NexusDownloadPresentation.latestForFile(it, scoped) }
                    current.copy(downloadRecords = scoped, downloadProgress = NexusDownloadPresentation.progress(chosen))
                }
            }
        }
    }

    fun installFile(fileId: String) {
        // A tap must not start multiple concurrent URL lookups or enqueue the same archive twice.
        val current = _state.value
        if (current.isLoadingFiles || current.fileListError != null ||
            NexusDownloadPresentation.exactFile(modId, fileId, current.files) == null) {
            _state.update { it.copy(error = "Select an exact file from the current Nexus file list") }
            return
        }
        if (NexusDownloadPresentation.blocksNewAdmission(NexusDownloadPresentation.latestForFile(fileId, current.downloadRecords))) {
            _state.update { it.copy(error = "This exact file already has an unresolved download; open Downloads") }
            return
        }
        if (!downloadLinkRequest.compareAndSet(false, true)) return
        _state.update { it.copy(isDownloading = true, resolvingFileId = fileId, lastRequestedFileId = fileId,
            error = null, admissionMessage = null, downloadErrorUrl = null,
            downloadProgress = ModDownloadProgress()) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val url = nexusSource.getDownloadUrl(modId, fileId)
                val modName = _state.value.mod?.name ?: "Unknown"
                // The service validates every archive; user approval is a persistent optional setting.
                val admission = downloadManager.startDownload(url, modName, modId, source, fileId)
                if (!admission.accepted) {
                    _state.update { it.copy(error = admission.userMessage, downloadErrorUrl = null) }
                } else {
                    _state.update { it.copy(admissionMessage = "Accepted file #$fileId · see Downloads") }
                }
                val scoped = downloadManager.recordsForMod(source, modId)
                _state.update { it.copy(downloadRecords = scoped,
                    downloadProgress = NexusDownloadPresentation.progress(NexusDownloadPresentation.latestForFile(fileId, scoped))) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                AppLogger.e(TAG, "Failed to get download URL", e)
                val (friendlyMessage, browserUrl) = mapDownloadError(e.message, fileId)
                _state.update { it.copy(error = friendlyMessage, downloadErrorUrl = browserUrl) }
            } finally {
                _state.update { it.copy(isDownloading = false, resolvingFileId = null) }
                downloadLinkRequest.set(false)
            }
        }
    }

    fun clearError() {
        _state.update { it.copy(error = null, downloadErrorUrl = null) }
    }

    private fun mapDownloadError(message: String?, fileId: String): Pair<String, String?> {
        val nexusUrl = NexusBrowserHandoff.createUrl(modId, fileId)
        if (message == null) return "Failed to start download" to null
        return when {
            message.contains("No File found", ignoreCase = true) ->
                "This file is no longer available for download" to null
            message.contains("Not Premium", ignoreCase = true) ||
                message.contains("premium", ignoreCase = true) ||
                message.contains("403") ->
                ("Direct Nexus download unavailable. Open the exact selected file in " +
                    "Iceraven or Firefox and finish any required Nexus steps.") to nexusUrl
            message.contains("429") ->
                "Rate limit reached. Please try again later." to null
            else -> "Nexus download link unavailable; try the exact file in your browser." to nexusUrl
        }
    }
}
