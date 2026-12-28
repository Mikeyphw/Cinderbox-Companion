package com.sdvsync.ui.viewmodels

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sdvsync.R
import com.sdvsync.cinderbox.CinderboxLayoutEvents
import com.sdvsync.logging.AppLogger
import com.sdvsync.saves.BundleManifest
import com.sdvsync.saves.ImportResult
import com.sdvsync.saves.SaveBundleManager
import com.sdvsync.saves.SaveFileManager
import com.sdvsync.saves.SaveMetadata
import com.sdvsync.saves.SaveMetadataParser
import com.sdvsync.steam.AuthState
import com.sdvsync.steam.SteamAuthenticator
import com.sdvsync.steam.SteamClientManager
import com.sdvsync.steam.SteamCloudService
import com.sdvsync.steam.SteamSessionStore
import com.sdvsync.sync.ConflictResolver
import com.sdvsync.sync.SyncDirection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SaveEntry(
    val folderName: String,
    val cloudMeta: SaveMetadata?,
    val localMeta: SaveMetadata?,
    val syncDirection: SyncDirection,
    val statusMessage: String,
    val hasCloud: Boolean,
    val hasLocal: Boolean
)

data class DashboardState(
    val saves: List<SaveEntry> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val error: String? = null,
    val isStagingMode: Boolean = false,
    val offlineMode: Boolean = false,
    val importPreview: BundleManifest? = null,
    val importUri: Uri? = null,
    val isImporting: Boolean = false,
    val importResult: String? = null,
    val workspaceLoaded: Boolean = false,
    val localInventoryKnown: Boolean = false,
    val cloudInventoryKnown: Boolean = false,
    val workspaceWarning: String? = null
)

class DashboardViewModel(
    private val context: Context,
    private val clientManager: SteamClientManager,
    private val authenticator: SteamAuthenticator,
    private val cloudService: SteamCloudService,
    private val saveFileManager: SaveFileManager,
    private val metadataParser: SaveMetadataParser,
    private val conflictResolver: ConflictResolver,
    private val bundleManager: SaveBundleManager,
    private val sessionStore: SteamSessionStore
) : ViewModel() {

    private val _state = MutableStateFlow(DashboardState())
    val state: StateFlow<DashboardState> = _state.asStateFlow()

    private var workspaceMode: String? = null
    private var legacyRequested = false
    private var workspaceJob: Job? = null
    @Volatile private var workspaceGeneration = 0L
    @Volatile private var observedCloudAccount = 0L

    fun configureNativeWorkspace(mode: String) {
        require(mode in setOf("local", "cloud", "selected"))
        check(workspaceMode == null || workspaceMode == mode) { "Cannot repurpose a native save model" }
        workspaceMode = mode
    }

    fun cancelWorkspaceRead() {
        workspaceGeneration++
        workspaceJob?.cancel()
        _state.update { it.copy(isLoading = false, isRefreshing = false) }
    }

    fun validateCloudObservation() {
        if (!clientManager.isLoggedIn || (observedCloudAccount != 0L && observedCloudAccount != sessionStore.steamId))
            clearCloudObservation()
    }

    fun clearCloudObservation() {
        observedCloudAccount = 0L
        cancelWorkspaceRead()
        _state.update { it.copy(saves = emptyList(), workspaceLoaded = false, cloudInventoryKnown = false,
            localInventoryKnown = false, offlineMode = true, error = null, workspaceWarning = null) }
    }

    /** Native local scans never use Steam; cloud listing never downloads every SaveGameInfo.
     * A selected review may obtain just the chosen save's metadata.
     */
    fun refreshWorkspaceSaves(includeCloud: Boolean, selected: String? = null) {
        val mode = if (selected != null) "selected" else if (includeCloud) "cloud" else "local"
        configureNativeWorkspace(mode)
        cancelWorkspaceRead()
        val generation = workspaceGeneration
        val account = if (includeCloud) sessionStore.steamId else 0L
        _state.update { it.copy(isLoading = true, workspaceLoaded = false, saves = emptyList(),
            localInventoryKnown = false, cloudInventoryKnown = false, error = null, workspaceWarning = null) }
        workspaceJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val localAttempt = try {
                    Result.success(saveFileManager.observeWorkspaceSaves(selected, includeMetadata = !includeCloud || selected != null))
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { Result.failure(e) }
                val local = localAttempt.getOrDefault(emptyMap())
                val cloudAttempt = if (includeCloud && clientManager.isLoggedIn && account != 0L) {
                    try { Result.success(cloudService.listCloudSaves()) }
                    catch (e: CancellationException) { throw e }
                    catch (e: Exception) { Result.failure(e) }
                } else null
                val cloud = cloudAttempt?.getOrNull().orEmpty()
                val names = when {
                    selected != null -> listOf(selected).filter { it in local || it in cloud }
                    includeCloud -> (local.keys + cloud.keys).sorted()
                    else -> local.keys.sorted()
                }.filter { runCatching { saveFileManager.requireSafeName(it) }.isSuccess }
                val entries = names.map { name ->
                    val cloudMeta = if (selected == name && includeCloud && name in cloud) {
                        cloud[name]?.firstOrNull { it.baseName == "SaveGameInfo" }?.let { info ->
                            try { metadataParser.parseFromBytes(cloudService.downloadFile(info.fullPath)) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { null }
                        }
                    } else null
                    SaveEntry(name, cloudMeta, local[name], SyncDirection.CONFLICT,
                        "Metadata observation only; review sync before changing files", name in cloud, name in local)
                }
                if (generation != workspaceGeneration) return@launch
                if (includeCloud && (account != sessionStore.steamId || !clientManager.isLoggedIn) && cloudAttempt != null) {
                    _state.update { it.copy(isLoading = false, offlineMode = true, workspaceWarning = "Steam session changed; refresh") }
                    return@launch
                }
                val cloudKnown = cloudAttempt?.isSuccess == true
                if (cloudKnown) observedCloudAccount = account
                _state.update { if (workspaceGeneration != generation) it else it.copy(saves = entries, isLoading = false, isRefreshing = false,
                    workspaceLoaded = true, localInventoryKnown = localAttempt.isSuccess,
                    cloudInventoryKnown = cloudKnown, offlineMode = !cloudKnown,
                    isStagingMode = saveFileManager.isStaging,
                    error = if (!includeCloud && localAttempt.isFailure) "Local save directory could not be read." else null,
                    workspaceWarning = when {
                        localAttempt.isFailure -> "Local save inventory unavailable; local presence is unverified."
                        includeCloud && !cloudKnown -> "Cloud listing unavailable or Steam offline."
                        else -> null
                    }) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                if (generation == workspaceGeneration) _state.update { it.copy(isLoading = false,
                    error = "Save observation failed; no files were changed.") }
            }
        }
    }

    init {
        viewModelScope.launch {
            CinderboxLayoutEvents.changed.collect {
                if (workspaceMode == "local") refreshWorkspaceSaves(false)
                else if (workspaceMode == null && legacyRequested) refresh()
            }
        }
    }

    fun refresh(isUserRefresh: Boolean = false) {
        if (workspaceMode != null) return
        legacyRequested = true
        viewModelScope.launch {
            _state.value = _state.value.copy(
                isLoading = !isUserRefresh,
                isRefreshing = isUserRefresh,
                error = null,
                isStagingMode = saveFileManager.isStaging,
                offlineMode = !clientManager.isLoggedIn
            )

            try {
                // Local-first: read local saves before requesting anything from Steam.
                val localSaves = try {
                    saveFileManager.listLocalSaves()
                } catch (e: Exception) {
                    AppLogger.w(TAG, "Local saves inaccessible", e)
                    emptyList()
                }
                val steamReady = clientManager.isLoggedIn
                var cloudAvailable = steamReady
                val cloudSaves = if (steamReady) {
                    try {
                        retryOnDisconnect { cloudService.listCloudSaves() }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        AppLogger.w(TAG, "Steam Cloud unavailable; showing local saves", e)
                        cloudAvailable = false
                        emptyMap()
                    }
                } else {
                    emptyMap()
                }
                val cloudMetadata = mutableMapOf<String, SaveMetadata>()

                for ((folderName, files) in cloudSaves) {
                    val infoFile = files.find { it.baseName == "SaveGameInfo" }
                    if (infoFile != null) {
                        try {
                            val data = retryOnDisconnect {
                                cloudService.downloadFile(infoFile.fullPath)
                            }
                            metadataParser.parseFromBytes(data)?.let {
                                cloudMetadata[folderName] = it
                            }
                        } catch (e: Exception) {
                            AppLogger.w(TAG, "Failed to parse SaveGameInfo for $folderName", e)
                        }
                    }
                }

                // Fetch local saves
                val localMap = localSaves.associateBy { it.folderName }

                // Merge into a unified list (use cloudSaves.keys so saves appear
                // even if SaveGameInfo metadata couldn't be parsed)
                val allFolderNames = (cloudSaves.keys + localMap.keys).distinct()
                val entries = allFolderNames.map { folderName ->
                    val cloudMeta = cloudMetadata[folderName]
                    val localMeta = localMap[folderName]?.metadata

                    val comparison = conflictResolver.compare(cloudMeta, localMeta)

                    SaveEntry(
                        folderName = folderName,
                        cloudMeta = cloudMeta,
                        localMeta = localMeta,
                        syncDirection = comparison.direction,
                        statusMessage = comparison.message,
                        hasCloud = folderName in cloudSaves,
                        hasLocal = folderName in localMap
                    )
                }.sortedByDescending {
                    maxOf(
                        it.cloudMeta?.daysPlayed ?: 0,
                        it.localMeta?.daysPlayed ?: 0
                    )
                }

                _state.value = DashboardState(
                    saves = entries,
                    isLoading = false,
                    isRefreshing = false,
                    isStagingMode = saveFileManager.isStaging,
                    offlineMode = !cloudAvailable
                )
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) {
                    if (currentCoroutineContext().isActive) {
                        _state.value = _state.value.copy(
                            isLoading = false,
                            isRefreshing = false,
                            error = context.getString(R.string.error_steam_connection)
                        )
                    }
                    throw e
                }
                AppLogger.e(TAG, "Failed to load saves", e)
                _state.value = _state.value.copy(
                    isLoading = false,
                    isRefreshing = false,
                    error = context.getString(R.string.error_load_saves_failed, e.message ?: "Unknown error")
                )
            }
        }
    }

    private suspend fun ensureSteamReady(): Boolean {
        if (clientManager.isLoggedIn) {
            return true
        }

        if (sessionStore.hasSession()) {
            AppLogger.d(TAG, "Saved Steam session found, resuming before refresh...")
            authenticator.loginWithSavedSession()
            if (clientManager.isLoggedIn) {
                return true
            }
            if (authenticator.authState.value is AuthState.Error) {
                return false
            }
            if (!sessionStore.hasSession()) {
                return false
            }
        } else {
            AppLogger.d(TAG, "Waiting for Steam login...")
        }

        return clientManager.awaitLoggedIn(timeoutMs = 30_000)
    }

    fun previewImport(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val inputStream = context.contentResolver.openInputStream(uri)
                if (inputStream == null) {
                    _state.value =
                        _state.value.copy(importResult = context.getString(R.string.import_error, "Cannot read file"))
                    return@launch
                }
                val manifest = inputStream.use { bundleManager.readManifest(it) }
                if (manifest == null) {
                    _state.value =
                        _state.value.copy(importResult = context.getString(R.string.import_error, "Invalid bundle"))
                    return@launch
                }
                _state.value = _state.value.copy(importPreview = manifest, importUri = uri)
            } catch (e: Exception) {
                AppLogger.e(TAG, "Preview import failed", e)
                _state.value = _state.value.copy(
                    importResult = context.getString(R.string.import_error, e.message ?: "Unknown error")
                )
            }
        }
    }

    fun confirmImport() {
        val uri = _state.value.importUri ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _state.value = _state.value.copy(isImporting = true, importPreview = null)
            try {
                val inputStream = context.contentResolver.openInputStream(uri)
                if (inputStream == null) {
                    _state.value = _state.value.copy(
                        isImporting = false,
                        importResult = context.getString(R.string.import_error, "Cannot read file")
                    )
                    return@launch
                }
                val result = inputStream.use { bundleManager.importBundle(it, null) }
                when (result) {
                    is ImportResult.Success -> {
                        _state.value = _state.value.copy(
                            isImporting = false,
                            importUri = null,
                            importResult = context.getString(R.string.import_success)
                        )
                        // Refresh saves list
                        refresh()
                    }
                    is ImportResult.Error -> {
                        _state.value = _state.value.copy(
                            isImporting = false,
                            importUri = null,
                            importResult = context.getString(R.string.import_error, result.message)
                        )
                    }
                }
            } catch (e: Exception) {
                AppLogger.e(TAG, "Import failed", e)
                _state.value = _state.value.copy(
                    isImporting = false,
                    importUri = null,
                    importResult = context.getString(R.string.import_error, e.message ?: "Unknown error")
                )
            }
        }
    }

    fun dismissImportPreview() {
        _state.value = _state.value.copy(importPreview = null, importUri = null)
    }

    fun clearImportResult() {
        _state.value = _state.value.copy(importResult = null)
    }

    /**
     * Retry an operation up to [maxRetries] times if it fails due to a Steam disconnect.
     * Waits for the connection to be re-established between retries.
     *
     * Steam often disconnects ~50ms after login (CM server redirect). The disconnect callback
     * takes up to ~1s to be processed by the callback loop, and auto-reconnect adds a 2s delay.
     * So we must wait long enough for the full disconnect→reconnect cycle to complete.
     */
    private suspend fun <T> retryOnDisconnect(maxRetries: Int = 5, block: suspend () -> T): T {
        var lastException: Exception? = null
        repeat(maxRetries) { attempt ->
            try {
                return block()
            } catch (e: Exception) {
                // If the coroutine itself was cancelled, propagate immediately.
                // Don't just check `is CancellationException` because
                // kotlinx.coroutines.CancellationException is a typealias for
                // java.util.concurrent.CancellationException, which Steam's
                // AsyncJobManager also throws when it cancels pending futures on disconnect.
                if (!currentCoroutineContext().isActive) throw e

                lastException = e
                AppLogger.w(TAG, "Cloud request failed (attempt ${attempt + 1}/$maxRetries): ${e::class.simpleName}")

                // Wait for the disconnect callback to be processed by the callback loop
                // and for auto-reconnect to kick in (callback loop ~1s + reconnect delay 2s)
                AppLogger.d(TAG, "Waiting 5s for disconnect processing + auto-reconnect...")
                delay(5000)

                // If still not logged in, wait for the auto-reconnect to fully complete
                if (!clientManager.isLoggedIn) {
                    AppLogger.d(
                        TAG,
                        "Not logged in yet (state=${clientManager.connectionState.value}), waiting for reconnection..."
                    )
                    val reconnected = clientManager.awaitLoggedIn(timeoutMs = 30_000)
                    if (!reconnected) {
                        throw RuntimeException("Lost connection to Steam", e)
                    }
                    // Extra stabilization delay after reconnect
                    delay(2000)
                }

                AppLogger.d(TAG, "Ready to retry (state=${clientManager.connectionState.value})")
            }
        }
        throw lastException ?: RuntimeException("Failed after $maxRetries retries")
    }

    companion object {
        private const val TAG = "Dashboard"
    }
}
