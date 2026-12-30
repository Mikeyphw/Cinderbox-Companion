package com.sdvsync.ui.viewmodels

import com.sdvsync.diagnostics.WorkspaceActivity
import com.sdvsync.diagnostics.WorkspaceActivityKind
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.sdvsync.logging.AppLogger
import com.sdvsync.saves.BackupInfo
import com.sdvsync.saves.SaveBackupManager
import com.sdvsync.saves.SaveFileManager
import com.sdvsync.saves.SaveMetadata
import com.sdvsync.saves.SaveMetadataParser
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicLong
import com.sdvsync.cinderbox.CinderboxInstallationAdapter
import com.sdvsync.mods.GameSessionObservation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class WorkspaceSaveBackupGroup(val name: String, val retainedCount: Int, val localPresent: Boolean)
data class WorkspaceBackupIndex(val groups: List<WorkspaceSaveBackupGroup> = emptyList(),
                                val loading: Boolean = false, val error: String? = null,
                                val localKnown: Boolean = false)

data class BackupListState(
    val saveFolderName: String = "",
    val backups: List<BackupInfo> = emptyList(),
    val currentMetadata: SaveMetadata? = null,
    val isLoading: Boolean = true,
    val isRestoring: Boolean = false,
    val restoreResult: String? = null,
    val error: String? = null
)

class BackupListViewModel(
    private val context: Context,
    private val backupManager: SaveBackupManager,
    private val saveFileManager: SaveFileManager,
    private val metadataParser: SaveMetadataParser
) : ViewModel() {

    companion object {
        private const val TAG = "BackupListVM"
        private val BACKUP_DATE_FORMAT = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)
        private val DISPLAY_DATE_FORMAT = SimpleDateFormat("MMM d, yyyy 'at' h:mm a", Locale.US)
    }

    private val _state = MutableStateFlow(BackupListState())
    private val _workspaceIndex = MutableStateFlow(WorkspaceBackupIndex())
    val workspaceIndex: StateFlow<WorkspaceBackupIndex> = _workspaceIndex.asStateFlow()
    private val loadGeneration = AtomicLong()
    private val indexGeneration = AtomicLong()

    fun loadWorkspaceIndex() {
        val generation = indexGeneration.incrementAndGet()
        _workspaceIndex.update { it.copy(loading = true, error = null) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val retained = backupManager.listRetainedSaveGroups()
                val local = try { saveFileManager.observeWorkspaceSaves(includeMetadata = false).keys }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                val names = (retained.keys + local.orEmpty()).sorted()
                _workspaceIndex.update { if (generation != indexGeneration.get()) it else WorkspaceBackupIndex(
                    groups = names.map { WorkspaceSaveBackupGroup(it, retained[it] ?: 0, it in local.orEmpty()) },
                    localKnown = local != null) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                _workspaceIndex.update { if (generation != indexGeneration.get()) it else it.copy(loading = false,
                    error = e.message ?: "Backup inventory unavailable") }
            }
        }
    }

    private suspend fun requireStopped() {
        val observation = CinderboxInstallationAdapter.observeGameSession(context)
        check(observation != GameSessionObservation.RUNNING) { "Close the game before changing save files" }
    }

    fun createWorkspaceBackup(saveFolderName: String) {
        if (_state.value.isRestoring || _state.value.isLoading || _state.value.saveFolderName != saveFolderName) return
        _state.update { it.copy(isRestoring = true, restoreResult = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.SAVE_BACKUP)
            try {
                try {
                    requireStopped()
                    val current = saveFileManager.captureTarget(saveFolderName)
                    check(current.files.isNotEmpty()) { "Local save is missing or unreadable" }
                    saveFileManager.checkTarget(current)
                    backupManager.backupSaveData(saveFolderName, current.files)
                    _state.update { it.copy(isRestoring = false, restoreResult = "Local backup created") }
                    loadBackups(saveFolderName)
                    loadWorkspaceIndex()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    _state.update { it.copy(isRestoring = false, restoreResult = "Backup failed: ${e.message}") }
                }
            } finally {
                _state.update { it.copy(isRestoring = false) }
                activity.close()
            }
        }
    }

    val state: StateFlow<BackupListState> = _state.asStateFlow()

    fun loadBackups(saveFolderName: String) {
        if (_state.value.isRestoring) return
        val generation = loadGeneration.incrementAndGet()
        _state.update { it.copy(saveFolderName = saveFolderName, backups = emptyList(), currentMetadata = null,
            isLoading = true, error = null, restoreResult = if (it.saveFolderName == saveFolderName) it.restoreResult else null) }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                // Get current local metadata
                val currentMeta = try { saveFileManager.observeWorkspaceSaves(selected = saveFolderName)[saveFolderName] }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }

                // List and parse backup info
                val backupDirs = backupManager.listBackups(saveFolderName)
                val backups = backupDirs.map { dir -> parseBackupInfo(dir) }

                _state.update {
                    if (generation != loadGeneration.get()) it else it.copy(
                        backups = backups,
                        currentMetadata = currentMeta,
                        isLoading = false
                    )
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                AppLogger.e(TAG, "Failed to load backups", e)
                _state.update { if (generation != loadGeneration.get()) it else it.copy(isLoading = false, error = e.message ?: "Failed to load backups") }
            }
        }
    }

    fun restoreBackup(backupDir: File) {
        if (_state.value.isRestoring || _state.value.isLoading) return
        val saveFolderName = _state.value.saveFolderName
        _state.update { it.copy(isRestoring = true, restoreResult = null) }

        viewModelScope.launch(Dispatchers.IO) {
            val activity = WorkspaceActivity.begin(WorkspaceActivityKind.SAVE_RESTORE)
            try {
                try {
                    requireStopped()
                    check(backupManager.recoverInterruptedLocalRestore()) {
                        "Unresolved local save restore requires manual inspection"
                    }
                    require(backupManager.listBackups(saveFolderName).any {
                        it.canonicalFile == backupDir.canonicalFile
                    }) { "Backup is not in the retained snapshots for this save" }
                    val backupFiles = mutableMapOf<String, ByteArray>()
                    backupDir.listFiles()?.forEach { file ->
                        require(file.isFile && !java.nio.file.Files.isSymbolicLink(file.toPath())) {
                            "Backup contains unsafe files"
                        }
                        saveFileManager.requireSafeName(file.name)
                        backupFiles[file.name] = file.readBytes()
                    }
                    check(backupFiles.isNotEmpty()) { "Backup is empty" }

                    val validation = com.sdvsync.saves.SaveValidator().validateSaveData(
                        backupFiles[saveFolderName], backupFiles["SaveGameInfo"])
                    check(validation.valid) { validation.errors.joinToString("; ") }
                    val target = saveFileManager.captureTarget(saveFolderName)
                    saveFileManager.writeRecoverable(target, backupFiles, backupManager) { requireStopped() }
                    _state.update { it.copy(isRestoring = false, restoreResult = "Restore complete and verified") }
                    loadBackups(saveFolderName)
                    loadWorkspaceIndex()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) {
                    AppLogger.e(TAG, "Restore failed", e)
                    _state.update {
                        it.copy(isRestoring = false, restoreResult = "Restore failed: ${e.message}")
                    }
                }
            } finally {
                _state.update { it.copy(isRestoring = false) }
                activity.close()
            }
        }
    }

    fun clearRestoreResult() {
        _state.update { it.copy(restoreResult = null) }
    }

    private fun parseBackupInfo(dir: File): BackupInfo {
        val metadata = try {
            val infoFile = File(dir, "SaveGameInfo")
            if (infoFile.isFile && !java.nio.file.Files.isSymbolicLink(infoFile.toPath())) metadataParser.parseFromFile(infoFile) else null
        } catch (e: Exception) {
            null
        }

        val files = dir.listFiles()?.filter { it.isFile && !java.nio.file.Files.isSymbolicLink(it.toPath()) } ?: emptyList()
        val totalSize = files.sumOf { it.length() }

        return BackupInfo(
            backupDir = dir,
            timestamp = formatTimestamp(dir.name),
            metadata = metadata,
            fileCount = files.size,
            totalSize = totalSize
        )
    }

    private fun formatTimestamp(dirName: String): String = try {
        val date = synchronized(BACKUP_DATE_FORMAT) { BACKUP_DATE_FORMAT.parse(dirName) }
        if (date != null) synchronized(DISPLAY_DATE_FORMAT) { DISPLAY_DATE_FORMAT.format(date) } else dirName
    } catch (_: Exception) {
        dirName
    }
}
