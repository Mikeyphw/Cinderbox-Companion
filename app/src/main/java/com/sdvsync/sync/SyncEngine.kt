package com.sdvsync.sync

import android.content.Context
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.sdvsync.R
import com.sdvsync.logging.AppLogger
import com.sdvsync.saves.SaveBackupManager
import com.sdvsync.saves.SaveFileManager
import com.sdvsync.saves.SaveMetadata
import com.sdvsync.saves.SaveMetadataParser
import com.sdvsync.saves.SaveValidator
import com.sdvsync.steam.SteamCloudService
import com.sdvsync.steam.cloudStamps
import com.sdvsync.saves.SaveWritePolicy
import com.sdvsync.cinderbox.CinderboxInstallationAdapter
import com.sdvsync.mods.GameSessionObservation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import com.sdvsync.widget.WidgetUpdateWorker

enum class SyncErrorCategory {
    NO_CLOUD_FILES,
    INVALID_DOWNLOAD,
    WRITE_FAILED,
    NETWORK_ERROR,
    NO_LOCAL_FILES,
    SAVE_IN_PROGRESS,
    INVALID_LOCAL,
    BACKUP_FAILED,
    LOCAL_NEWER,
    CLOUD_NEWER,
    UNKNOWN
}

sealed class SyncResult {
    data class Success(val message: String, val warning: String? = null) : SyncResult()
    data class Error(val message: String, val category: SyncErrorCategory = SyncErrorCategory.UNKNOWN) : SyncResult()
    data class NeedsConflictResolution(val comparison: SyncComparison, val witness: SyncConflictWitness? = null) : SyncResult()
}

class SyncEngine(
    private val context: Context,
    private val cloudService: SteamCloudService,
    private val saveFileManager: SaveFileManager,
    private val saveValidator: SaveValidator,
    private val backupManager: SaveBackupManager,
    private val metadataParser: SaveMetadataParser,
    private val conflictResolver: ConflictResolver
) {
    companion object {
        private const val TAG = "SyncEngine"
        private val operationLock = Mutex()
    }

    suspend fun pullSave(saveFolderName: String, force: Boolean = false,
        onProgress: ((String) -> Unit)? = null): SyncResult =
        executeRequestedSync(saveFolderName, SyncPreviewDirection.PULL, force, onProgress = onProgress)

    suspend fun pushSave(saveFolderName: String, force: Boolean = false,
        onProgress: ((String) -> Unit)? = null): SyncResult =
        executeRequestedSync(saveFolderName, SyncPreviewDirection.PUSH, force, onProgress = onProgress)

    private suspend fun requireGameIdle() {
        check(CinderboxInstallationAdapter.observeGameSession(context) != GameSessionObservation.RUNNING) {
            "Close the game before syncing saves"
        }
    }

    /** One captured set of bytes and exact cloud identities drive validation, conflict decision,
     * preimage backup, and commit. No user-visible review or redundant download. */
    suspend fun executeRequestedSync(folder: String, direction: SyncPreviewDirection,
        force: Boolean = false, conflict: SyncConflictWitness? = null,
        approvedPreview: SyncChangePreview? = null,
        onProgress: ((String) -> Unit)? = null): SyncResult = withContext(Dispatchers.IO) {
        operationLock.withLock {
            try {
                if (force && conflict == null)
                    return@withLock SyncResult.Error("Choose which copy to keep after a fresh conflict check")
                requireGameIdle()
                val account = cloudService.accountIdentity()
                val local = saveFileManager.captureTarget(folder)
                val remote = cloudService.exactSaveFiles(folder, account)
                val stamps = cloudStamps(remote)
                if (direction == SyncPreviewDirection.PULL && remote.isEmpty())
                    return@withLock SyncResult.Error(context.getString(R.string.sync_error_no_cloud_files, folder), SyncErrorCategory.NO_CLOUD_FILES)
                if (direction == SyncPreviewDirection.PUSH && local.files.isEmpty())
                    return@withLock SyncResult.Error(context.getString(R.string.sync_error_no_local_files, folder), SyncErrorCategory.NO_LOCAL_FILES)
                val preview = SyncChangePreviewBuilder.build(folder, direction, force, local.files, stamps)
                if (approvedPreview != null && (approvedPreview.saveFolder != folder ||
                        approvedPreview.direction != direction || approvedPreview.fingerprint != preview.fingerprint))
                    return@withLock SyncResult.Error("Save files changed; select sync again")
                val witness = SyncConflictWitness.capture(folder, local.scope, local.exists, account, local.files, stamps)
                check(remote.size <= 512 && stamps.sumOf { it.size } <= SaveFileManager.MAX_SAVE_BYTES) { "Cloud save exceeds command payload limit" }
                val cloudFiles = linkedMapOf<String, ByteArray>()
                var decodedSize = 0L
                for ((index, file) in remote.withIndex()) {
                    onProgress?.invoke(context.getString(R.string.sync_progress_downloading_file, index + 1, remote.size))
                    check(cloudService.accountIdentity() == account) { "Steam account changed" }
                    val bytes = cloudService.downloadFile(file.fullPath, file)
                    decodedSize += bytes.size
                    check(decodedSize <= SaveFileManager.MAX_SAVE_BYTES) { "Decoded cloud save exceeds command payload limit" }
                    cloudFiles[file.baseName] = bytes
                }
                check(cloudStamps(cloudService.exactSaveFiles(folder, account)) == stamps) { "Cloud files changed while checking sync" }
                saveFileManager.checkTarget(local)
                val source = if (direction == SyncPreviewDirection.PULL) cloudFiles else local.files
                val destination = if (direction == SyncPreviewDirection.PULL) local.files else cloudFiles
                val validation = saveValidator.validateSaveData(source[folder], source["SaveGameInfo"])
                if (!validation.valid || source.keys.any { it.contains("_STARDEWVALLEYSAVETMP") || it.endsWith(".sdvsync_tmp") })
                    return@withLock SyncResult.Error(validation.errors.joinToString(", ").ifBlank { "Save contains in-progress files" },
                        if (direction == SyncPreviewDirection.PULL) SyncErrorCategory.INVALID_DOWNLOAD else SyncErrorCategory.INVALID_LOCAL)
                val cloudMeta = cloudFiles["SaveGameInfo"]?.let(metadataParser::parseFromBytes)
                val localMeta = local.files["SaveGameInfo"]?.let(metadataParser::parseFromBytes)
                val comparison = conflictResolver.compare(cloudMeta, localMeta)
                // Equal progress is not proof of identical bytes; only an exact no-op is skipped.
                if (SaveWritePolicy.sameFiles(destination, destination + source))
                    return@withLock SyncResult.Success(context.getString(R.string.sync_already_in_sync))
                val conflictMessage = SyncConflictPolicy.reason(direction, comparison.direction,
                    destination.isNotEmpty(), cloudMeta != null && localMeta != null)
                if ((force && conflict != null && conflict != witness) || (!force && conflictMessage != null)) {
                    return@withLock SyncResult.NeedsConflictResolution(comparison.copy(
                        direction = SyncDirection.CONFLICT,
                        message = if (force) "Save files changed since your choice. Select the copy to keep again."
                            else requireNotNull(conflictMessage)), witness)
                }
                requireGameIdle()
                if (direction == SyncPreviewDirection.PULL) {
                    onProgress?.invoke(context.getString(R.string.sync_progress_writing))
                    saveFileManager.writeRecoverable(local, cloudFiles, backupManager) {
                        requireGameIdle()
                        check(cloudStamps(cloudService.exactSaveFiles(folder, account)) == stamps) {
                            "Cloud source changed before local save activation"
                        }
                    }
                } else {
                    if (cloudFiles.isNotEmpty()) {
                        onProgress?.invoke(context.getString(R.string.sync_progress_backing_up_cloud))
                        backupManager.backupSaveData(folder, cloudFiles)
                    }
                    requireGameIdle()
                    saveFileManager.checkTarget(local)
                    onProgress?.invoke(context.getString(R.string.sync_progress_uploading))
                    cloudService.uploadSave(folder, local.files, expectedTarget = stamps, expectedAccount = account) { uploaded, total ->
                        onProgress?.invoke(context.getString(R.string.sync_progress_uploading_file, uploaded, total))
                    }
                }
                val meta = if (direction == SyncPreviewDirection.PULL) cloudMeta else localMeta
                val day = meta?.let(::formatDisplayDate)
                val message = when (direction) {
                    SyncPreviewDirection.PULL -> if (day == null) context.getString(R.string.sync_pull_success)
                        else context.getString(R.string.sync_pull_success_with_day, day)
                    SyncPreviewDirection.PUSH -> if (day == null) context.getString(R.string.sync_push_success)
                        else context.getString(R.string.sync_push_success_with_day, day)
                }
                enqueueWidgetUpdate()
                SyncResult.Success(message, if (direction == SyncPreviewDirection.PULL && cloudMeta != null)
                    conflictResolver.checkVersionCompatibility(cloudMeta.gameVersion, localMeta?.gameVersion) else null)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (e: Exception) {
                AppLogger.e(TAG, "Sync command stopped", e)
                SyncResult.Error(e.message ?: "Sync could not be completed; inspect retained backups", categorizeException(e))
            }
        }
    }

    /** Legacy read-only preview; normal direct commands do not require a preview round trip. */
    suspend fun previewChanges(saveFolderName: String, direction: SyncPreviewDirection,
                               force: Boolean = false): SyncChangePreview {
        val local = saveFileManager.captureTarget(saveFolderName)
        val account = cloudService.accountIdentity()
        val cloud = cloudStamps(cloudService.exactSaveFiles(saveFolderName, account))
        return SyncChangePreviewBuilder.build(saveFolderName, direction, force, local.files, cloud)
    }

    /** Legacy exact preview remains a revalidated input; no stale preview can grant a force write. */
    suspend fun executeReviewedSync(preview: SyncChangePreview,
        onProgress: ((String) -> Unit)? = null): SyncResult =
        executeRequestedSync(preview.saveFolder, preview.direction, preview.force,
            approvedPreview = preview, onProgress = onProgress)

    private fun categorizeException(e: Exception): SyncErrorCategory {
        val root = e.cause ?: e
        return when {
            root is java.net.UnknownHostException -> SyncErrorCategory.NETWORK_ERROR
            root is java.net.SocketTimeoutException -> SyncErrorCategory.NETWORK_ERROR
            root is java.net.ConnectException -> SyncErrorCategory.NETWORK_ERROR
            root is javax.net.ssl.SSLException -> SyncErrorCategory.NETWORK_ERROR
            root is java.net.ProtocolException -> SyncErrorCategory.NETWORK_ERROR
            e.message?.contains("Unable to resolve host", ignoreCase = true) == true -> SyncErrorCategory.NETWORK_ERROR
            e.message?.contains("timeout", ignoreCase = true) == true -> SyncErrorCategory.NETWORK_ERROR
            else -> SyncErrorCategory.UNKNOWN
        }
    }

    private fun enqueueWidgetUpdate() {
        try {
            val request = OneTimeWorkRequestBuilder<WidgetUpdateWorker>().build()
            WorkManager.getInstance(context).enqueue(request)
        } catch (e: Exception) {
            AppLogger.w(TAG, "Widget update failed (non-critical)", e)
        }
    }

    private fun formatDisplayDate(meta: SaveMetadata): String {
        val seasonName = when (meta.season) {
            0 -> context.getString(R.string.save_season_spring)
            1 -> context.getString(R.string.save_season_summer)
            2 -> context.getString(R.string.save_season_fall)
            3 -> context.getString(R.string.save_season_winter)
            else -> context.getString(R.string.save_season_unknown)
        }
        return context.getString(R.string.save_display_date, seasonName, meta.dayOfMonth, meta.year)
    }
}
