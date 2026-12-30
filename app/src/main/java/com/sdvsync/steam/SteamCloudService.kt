package com.sdvsync.steam

import com.sdvsync.logging.AppLogger
import com.sdvsync.util.GzipUtil
import com.sdvsync.sync.CloudFileStamp
import `in`.dragonbra.javasteam.enums.EResult
import `in`.dragonbra.javasteam.steam.handlers.steamcloud.*
import java.security.MessageDigest
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class CloudFile(
    val filename: String,
    val size: Int,
    val sha: ByteArray,
    val timestamp: Long,
    val pathPrefix: String
) {
    /** Full path including prefix, e.g. "%WinAppDataRoaming%StardewValley/Saves/CHAD_419795178/SaveGameInfo" */
    val fullPath: String get() {
        if (pathPrefix.isEmpty()) return filename
        // Prefix already ends with "/" — don't add another
        return if (pathPrefix.endsWith("/")) "$pathPrefix$filename" else "$pathPrefix/$filename"
    }

    /** Just the file name without any directory components, e.g. "SaveGameInfo" */
    val baseName: String get() = filename.substringAfterLast("/")

    /** The save folder name (parent directory), e.g. "CHAD_419795178" */
    val saveFolderName: String? get() {
        val parts = fullPath.split("/")
        // Save folder is the second-to-last component (parent dir of the file)
        return if (parts.size >= 2) parts[parts.size - 2] else null
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CloudFile) return false
        return filename == other.filename && fullPath == other.fullPath
    }

    override fun hashCode(): Int = fullPath.hashCode()
}

class SteamCloudService(private val clientManager: SteamClientManager, private val httpClient: OkHttpClient) {
    companion object {
        private const val TAG = "SteamCloud"
        const val STARDEW_APP_ID = 413150
    }

    internal fun accountIdentity(): Long = clientManager.requireCloudAccount()

    /** Strict command observation; display-only listCloudSaves retains its legacy deduplication. */
    internal suspend fun exactSaveFiles(folder: String, account: Long): List<CloudFile> {
        check(accountIdentity() == account) { "Steam account changed" }
        val files = listCloudFiles().filter { it.saveFolderName == folder }
        check(accountIdentity() == account) { "Steam account changed" }
        require(files.map { it.baseName }.distinct().size == files.size) {
            "Multiple cloud paths contain the same save filename; resolve cloud copies first"
        }
        require(files.size <= 512 && files.all { it.size in 0..536870912 && it.sha.size == 20 }) {
            "Cloud file metadata is incomplete or exceeds save limits"
        }
        return files.sortedBy { it.fullPath }
    }

    /**
     * Enumerate all cloud files for Stardew Valley.
     * Uses getAppFileListChange with syncedChangeNumber=0 to get ALL files.
     */
    suspend fun listCloudFiles(): List<CloudFile> = withContext(Dispatchers.IO) {
        val cloud = clientManager.cloud

        AppLogger.d(TAG, "Requesting cloud file list for AppID $STARDEW_APP_ID...")
        val changeList = cloud.getAppFileListChange(STARDEW_APP_ID, 0).await()

        // Metadata counts are useful; filenames, path prefixes and machine names
        // are private user data and must never be written to diagnostic logs.
        AppLogger.d(TAG, "Steam Cloud metadata received: ${changeList.files.size} entries")

        changeList.files.map { file ->
            val prefix = if (file.pathPrefixIndex in changeList.pathPrefixes.indices) {
                changeList.pathPrefixes[file.pathPrefixIndex]
            } else {
                ""
            }



            CloudFile(
                filename = file.filename,
                size = file.rawFileSize,
                sha = file.shaFile,
                timestamp = file.timestamp.time,
                pathPrefix = prefix
            )
        }
    }

    /**
     * Group cloud files into save folders.
     * Returns map of saveFolderName -> list of CloudFiles.
     *
     * Deduplicates files with the same baseName within a save folder,
     * preferring the one with the canonical Stardew Valley path prefix
     * (contains "%WinAppDataRoaming%"). This handles orphaned files
     * from uploads that used the wrong path prefix.
     */
    suspend fun listCloudSaves(): Map<String, List<CloudFile>> = listCloudFiles()
        .filter { it.saveFolderName != null }
        .groupBy { it.saveFolderName!! }
        .mapValues { (_, files) ->
            files.groupBy { it.baseName }.map { (_, dupes) ->
                if (dupes.size == 1) {
                    dupes.first()
                } else {
                    // Prefer canonical prefix (%WinAppDataRoaming%), fall back to longest prefix
                    dupes.firstOrNull { it.pathPrefix.contains("%WinAppDataRoaming%") }
                        ?: dupes.maxByOrNull { it.pathPrefix.length }
                        ?: dupes.first()
                }
            }
        }

    /**
     * Download a single file from Steam Cloud.
     * Returns the raw file bytes.
     */
    suspend fun downloadFile(filename: String, expected: CloudFile? = null): ByteArray = withContext(Dispatchers.IO) {
        val cloud = clientManager.cloud

        val downloadInfo = cloud.clientFileDownload(
            STARDEW_APP_ID,
            filename
        ).await()

        val protocol = if (downloadInfo.useHttps) "https" else "http"
        val url = "$protocol://${downloadInfo.urlHost}${downloadInfo.urlPath}"

        val requestBuilder = Request.Builder().url(url).get()
        for (header in downloadInfo.requestHeaders) {
            requestBuilder.addHeader(header.name, header.value)
        }

        val rawBytes = httpClient.newCall(requestBuilder.build()).execute().use { response ->
            if (!response.isSuccessful) throw RuntimeException("Download failed: HTTP ${response.code}")
            val body = response.body ?: error("Empty response body")
            if (expected == null) body.bytes() else {
                check(expected.size.toLong() in 0..com.sdvsync.saves.SaveFileManager.MAX_SAVE_BYTES) { "Cloud file exceeds command limit" }
                body.byteStream().use { GzipUtil.readBounded(it, expected.size.toLong()) }
            }
        }
        if (expected != null) {
            check(expected.fullPath == filename && rawBytes.size == expected.size &&
                sha1(rawBytes).contentEquals(expected.sha)) { "Cloud file changed while downloading" }
        }

        AppLogger.d(TAG, "Steam Cloud file download completed: ${rawBytes.size} bytes")

        // Stardew Valley 1.6+ saves are gzip-compressed XML.
        // Steam Cloud stores them as-is, so decompress for all callers.
        val result = if (expected == null) GzipUtil.decompressIfGzip(rawBytes)
            else GzipUtil.decodeVerified(rawBytes, com.sdvsync.saves.SaveFileManager.MAX_SAVE_BYTES)
        AppLogger.d(TAG, "Steam Cloud payload decoded: ${result.size} bytes")
        result
    }

    /**
     * Download all files for a specific save folder.
     * Returns map of baseName -> bytes (e.g. "SaveGameInfo" -> bytes).
     * Uses the deduped cloud file list to avoid downloading orphaned duplicates.
     */
    suspend fun downloadSave(
        saveFolderName: String,
        onProgress: ((downloaded: Int, total: Int) -> Unit)? = null
    ): Map<String, ByteArray> = withContext(Dispatchers.IO) {
        val cloudSaves = listCloudSaves()
        val saveFiles = cloudSaves[saveFolderName]

        if (saveFiles.isNullOrEmpty()) {
            throw RuntimeException("No files found for save: $saveFolderName")
        }

        val result = mutableMapOf<String, ByteArray>()
        saveFiles.forEachIndexed { index, file ->
            onProgress?.invoke(index, saveFiles.size)
            val data = downloadFile(file.fullPath)
            result[file.baseName] = data
        }
        onProgress?.invoke(saveFiles.size, saveFiles.size)
        result
    }

    /** Upload changed files, preserving their existing full paths and all other cloud files. */
    suspend fun uploadSave(
        saveFolderName: String,
        files: Map<String, ByteArray>,
        expectedTarget: List<CloudFileStamp>? = null,
        expectedAccount: Long? = null,
        onProgress: ((uploaded: Int, total: Int) -> Unit)? = null
    ) = withContext(Dispatchers.IO) {
        val cloud = clientManager.cloud
        if (expectedAccount != null) check(accountIdentity() == expectedAccount) { "Steam account changed" }
        val current = listCloudFiles()
        if (expectedTarget != null) check(cloudStamps(current.filter { it.saveFolderName == saveFolderName }) == expectedTarget) {
            "Cloud files changed before upload; sync stopped"
        }
        if (expectedAccount != null) check(accountIdentity() == expectedAccount) { "Steam account changed" }
        val uploads = planCloudUploads(saveFolderName, files, current)
        if (uploads.isEmpty()) {
            onProgress?.invoke(files.size, files.size)
            return@withContext
        }

        // Begin batch
        val batchResponse = cloud.beginAppUploadBatch(
            appId = STARDEW_APP_ID,
            machineName = "SDV-Sync-Android",
            filesToUpload = uploads.keys.toList(),
            filesToDelete = emptyList(),
            clientId = 0L,
            appBuildId = 0L
        ).await()

        val batchId = batchResponse.batchID
        AppLogger.d(TAG, "uploadSave: batch started, fileCount=${uploads.size}")

        try {
            var uploadedCount = 0
            for ((fullPath, data) in uploads) {
                if (expectedAccount != null) check(accountIdentity() == expectedAccount) { "Steam account changed during upload" }
                val sha = sha1(data)

                AppLogger.d(TAG, "uploadSave: uploading file (${data.size} bytes)")
                onProgress?.invoke(uploadedCount, uploads.size)

                val uploadInfo = cloud.beginFileUpload(
                    appId = STARDEW_APP_ID,
                    fileSize = data.size,
                    rawFileSize = data.size,
                    fileSha = sha,
                    timestamp = Date(),
                    filename = fullPath,
                    uploadBatchId = batchId
                ).await()

                // Upload each block via HTTP
                for (block in uploadInfo.blockRequests) {
                    val protocol = if (block.useHttps) "https" else "http"
                    val url = "$protocol://${block.urlHost}${block.urlPath}"

                    val blockData = if (block.blockLength < data.size) {
                        data.copyOfRange(
                            block.blockOffset.toInt(),
                            (block.blockOffset + block.blockLength).toInt()
                        )
                    } else {
                        data
                    }

                    val body = blockData.toRequestBody("application/octet-stream".toMediaType())
                    val requestBuilder = Request.Builder().url(url).put(body)
                    for (header in block.requestHeaders) {
                        requestBuilder.addHeader(header.name, header.value)
                    }

                    val response = httpClient.newCall(requestBuilder.build()).execute()
                    if (!response.isSuccessful) {
                        throw RuntimeException(
                            "Steam Cloud upload block failed: HTTP ${response.code}"
                        )
                    }
                    response.close()
                }

                // Commit the file upload
                val committed = cloud.commitFileUpload(
                    transferSucceeded = true,
                    appId = STARDEW_APP_ID,
                    fileSha = sha,
                    filename = fullPath
                ).await()

                if (!committed) {
                    throw RuntimeException("Steam Cloud upload commit failed")
                }

                uploadedCount++
                AppLogger.d(TAG, "uploadSave: committed $uploadedCount/${uploads.size} files")
            }

            onProgress?.invoke(uploads.size, uploads.size)

            // Complete the batch
            cloud.completeAppUploadBatch(
                appId = STARDEW_APP_ID,
                batchId = batchId,
                batchEResult = EResult.OK
            ).await()
            AppLogger.d(TAG, "uploadSave: batch completed successfully")
        } catch (e: Exception) {
            // Always complete batch, even on failure
            try {
                cloud.completeAppUploadBatch(
                    appId = STARDEW_APP_ID,
                    batchId = batchId,
                    batchEResult = EResult.Fail
                ).await()
            } catch (_: Exception) {
                // Ignore cleanup errors
            }
            throw e
        }
        if (expectedAccount != null) {
            check(accountIdentity() == expectedAccount) { "Steam account changed after upload" }
            val verified = exactSaveFiles(saveFolderName, expectedAccount).associateBy { it.fullPath }
            check(uploads.all { (path, bytes) ->
                verified[path]?.let { it.size == bytes.size && it.sha.contentEquals(sha1(bytes)) } == true
            }) { "Upload completion needs verification; cloud backup retained" }
            if (expectedTarget != null) {
                val untouched = expectedTarget.filter { it.remoteIdentity !in uploads.keys }
                check(cloudStamps(verified.values.toList()).filter { it.remoteIdentity !in uploads.keys } == untouched) {
                    "Unrelated cloud files changed during upload; cloud backup retained"
                }
            }
        }
    }

    private fun sha1(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-1").digest(data)
}

internal fun cloudStamps(files: List<CloudFile>): List<CloudFileStamp> = files.map {
    CloudFileStamp(it.baseName, it.size.toLong(), it.sha.joinToString("") { byte -> "%02x".format(byte) },
        it.timestamp, it.fullPath)
}.sortedBy { it.remoteIdentity }
