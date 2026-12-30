package com.sdvsync.saves

import com.sdvsync.cinderbox.CinderboxPaths
import com.sdvsync.BuildConfig
import com.sdvsync.fileaccess.FileAccessStrategy
import com.sdvsync.fileaccess.SAFFileAccess
import com.sdvsync.fileaccess.ManualFileAccess
import com.sdvsync.fileaccess.AllFilesAccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import com.sdvsync.logging.AppLogger
import java.io.File

class SaveFileManager(private val metadataParser: SaveMetadataParser, private val resolveLocation: () -> SaveLocation) {
    companion object {
        private const val TAG = "SaveFileManager"
        internal const val MAX_SAVE_BYTES = 512L * 1024 * 1024
        val SDV_SAVE_PATH = if (BuildConfig.CBNX_LAB) CinderboxPaths.SAVES_DIR else
            "/storage/emulated/0/Android/data/com.chucklefish.stardewvalley/files/Saves"
        val CINDERBOX_SAVE_PATH = CinderboxPaths.SAVES_DIR
    }

    // Shared across all injected command routes; do not interleave writes to a save.
    private val mutationLock = Mutex()

    internal data class SaveTarget(val folder: String, val location: SaveLocation,
        val scope: String, val exists: Boolean, val files: Map<String, ByteArray>)

    private fun scope(location: SaveLocation): String = location.fileAccess.javaClass.name + ":" +
        location.basePath + ":" + ((location.fileAccess as? SAFFileAccess)?.saveTreeIdentity ?: "")

    internal suspend fun captureTarget(folder: String): SaveTarget {
        requireSafeName(folder)
        val location = resolveLocation()
        return observeTarget(folder, location)
    }

    private suspend fun observeTarget(folder: String, location: SaveLocation): SaveTarget {
        val (access, base) = location
        val root = File(base)
        val direct = access is ManualFileAccess || access is AllFilesAccess
        if (direct) com.sdvsync.local.PlatformStoragePaths.requireSafe(root)
        val directories = checkNotNull(access.listDirectories(root)) { "Local save storage is unavailable" }
        val dir = File(root, folder)
        if (direct) com.sdvsync.local.PlatformStoragePaths.requireSafe(dir)
        val present = folder in directories
        if (!present) {
            check(!access.exists(dir)) { "A different entry occupies the selected save path" }
            return SaveTarget(folder, location, scope(location), false, emptyMap())
        }
        check(access.listDirectories(dir)?.isEmpty() == true) { "Save folder is unreadable or contains nested directories" }
        val names = checkNotNull(access.listFiles(dir)) { "Cannot list the selected save" }
        require(names.size <= 512 && names.distinct().size == names.size) { "Oversized or ambiguous save" }
        if (direct) checkNotNull(dir.listFiles()).forEach {
            com.sdvsync.local.PlatformStoragePaths.requireSafe(it)
            check(it.isFile && it.name in names) { "Unsafe or unlisted save entry" }
        }
        val files = linkedMapOf<String, ByteArray>()
        var total = 0L
        for (name in names.sorted()) {
            requireSafeName(name)
            check(!name.endsWith(".sdvsync_tmp") && !name.contains("_STARDEWVALLEYSAVETMP")) {
                "An interrupted or in-progress save write must be resolved first"
            }
            val path = File(dir, name)
            if (direct) check(path.length() <= MAX_SAVE_BYTES - total) { "Save exceeds command payload limit" }
            val bytes = checkNotNull(access.readFile(path)) { "Cannot read save file: $name" }
            total += bytes.size
            check(total <= MAX_SAVE_BYTES) { "Save exceeds command payload limit" }
            files[name] = bytes
        }
        return SaveTarget(folder, location, scope(location), true, files)
    }

    internal suspend fun checkTarget(expected: SaveTarget) {
        check(scope(resolveLocation()) == expected.scope) { "Save storage changed; select the action again" }
        val current = observeTarget(expected.folder, expected.location)
        check(current.exists == expected.exists && SaveWritePolicy.sameFiles(current.files, expected.files)) {
            "Save files changed; select the action again"
        }
    }

    /** Preserve the complete preimage, including target-only files; hold the exact provider
     * and folder across validation, backup, commit and verification. */
    internal suspend fun writeRecoverable(expected: SaveTarget, files: Map<String, ByteArray>,
        backupManager: SaveBackupManager, beforeMutation: suspend () -> Unit) = withContext(Dispatchers.IO) {
        mutationLock.withLock {
            files.keys.forEach(::requireSafeName)
            require(files.isNotEmpty() && files.size <= 512 && files.values.sumOf { it.size.toLong() } <= MAX_SAVE_BYTES &&
                files.keys.none { it.endsWith(".sdvsync_tmp") || it.contains("_STARDEWVALLEYSAVETMP") }) { "Invalid incoming save files" }
            beforeMutation()
            check(backupManager.recoverInterruptedLocalRestore()) { "Unresolved save restore requires recovery" }
            checkTarget(expected)
            if (SaveWritePolicy.sameFiles(expected.files, expected.files + files)) return@withLock
            if (expected.files.isNotEmpty()) backupManager.backupSaveData(expected.folder, expected.files)
            beforeMutation()
            checkTarget(expected)
            val target = File(expected.location.basePath, expected.folder)
            val access = expected.location.fileAccess
            if (access is ManualFileAccess || access is AllFilesAccess) {
                // The M11 directory-level journal makes direct imports/pulls/restores recoverable across process death.
                backupManager.writeDirectSave(target, expected.exists, expected.files, files) {
                    kotlinx.coroutines.runBlocking {
                        beforeMutation()
                        check(scope(resolveLocation()) == expected.scope) { "Save storage changed during staging" }
                    }
                }
                val after = observeTarget(expected.folder, expected.location)
                check(SaveWritePolicy.sameFiles(after.files, expected.files + files)) { "Committed save needs verification; backup retained" }
            } else {
                // Non-direct providers cannot perform a directory swap. Keep their original
                // destination binding, verify readback and compensate only known postimages.
                try {
                    check(writeFiles(expected.location, expected.folder, files)) { "Save write failed" }
                    val after = observeTarget(expected.folder, expected.location)
                    check(SaveWritePolicy.sameFiles(after.files, expected.files + files)) { "Save readback mismatch" }
                } catch (failure: Exception) {
                    val restored = withContext(NonCancellable) {
                        runCatching {
                            beforeMutation()
                            val current = observeTarget(expected.folder, expected.location)
                            check(SaveWritePolicy.canCompensate(expected.files, files, current.files)) {
                                "Save changed outside this operation"
                            }
                            val originals = expected.files.filterKeys { it in files }
                            if (originals.isNotEmpty()) check(writeFiles(expected.location, expected.folder, originals))
                            for (added in files.keys - expected.files.keys) {
                                if (added in current.files) check(access.deleteFile(File(target, added)))
                            }
                            check(SaveWritePolicy.sameFiles(observeTarget(expected.folder, expected.location).files, expected.files))
                        }.isSuccess
                    }
                    if (failure is kotlinx.coroutines.CancellationException) throw failure
                    error(if (restored) "Save write failed; original files verified" else "Save write interrupted; preimage retained, inspect recovery")
                }
            }
        }
    }

    /** True when SAF points to a staging directory instead of the game folder. */
    val isStaging: Boolean
        get() = resolveLocation().basePath.let { it != SDV_SAVE_PATH && it != CINDERBOX_SAVE_PATH }

    /**
     * List all local saves with their metadata.
     */
    suspend fun listLocalSaves(): List<LocalSave> {
        val (fileAccess, basePath) = resolveLocation()
        val savesDir = File(basePath)
        val folders = fileAccess.listDirectories(savesDir) ?: return emptyList()
        AppLogger.d(TAG, "listLocalSaves: found ${folders.size} folders in $basePath")

        return folders.mapNotNull { folderName ->
            val saveDir = File(savesDir, folderName)
            val infoFile = File(saveDir, "SaveGameInfo")

            val infoData = fileAccess.readFile(infoFile) ?: return@mapNotNull null
            val metadata = metadataParser.parseFromBytes(infoData) ?: return@mapNotNull null

            LocalSave(
                folderName = folderName,
                metadata = metadata,
                directory = saveDir
            )
        }
    }

    /** Read-only workspace observation. Unavailable directory is not an empty inventory.
     * Folder identities remain visible even if SaveGameInfo cannot be parsed.
     */
    suspend fun observeWorkspaceSaves(selected: String? = null, includeMetadata: Boolean = true): Map<String, SaveMetadata?> {
        selected?.let(::requireSafeName)
        val (fileAccess, basePath) = resolveLocation()
        val folders = checkNotNull(fileAccess.listDirectories(File(basePath))) { "Local save directory is unavailable" }
        return folders.distinct().filter { name ->
            runCatching { requireSafeName(name) }.isSuccess && (selected == null || name == selected)
        }.associateWith { name ->
            if (!includeMetadata) null else {
                try {
                    fileAccess.readFile(File(File(basePath, name), "SaveGameInfo"))
                        ?.let { metadataParser.parseFromBytes(it) }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (_: Exception) { null }
            }
        }
    }

    /**
     * Read all files for a specific local save.
     * Returns map of filename -> bytes.
     */
    suspend fun readLocalSave(saveFolderName: String): Map<String, ByteArray> {
        requireSafeName(saveFolderName)
        val (fileAccess, basePath) = resolveLocation()
        val saveDir = File(basePath, saveFolderName)
        val files = fileAccess.listFiles(saveDir) ?: run {
            check(!fileAccess.exists(saveDir)) { "Cannot read save folder: $saveFolderName" }
            return emptyMap()
        }

        val result = mutableMapOf<String, ByteArray>()
        for (filename in files) {
            requireSafeName(filename)
            if (filename.endsWith(".sdvsync_tmp")) continue
            result[filename] = checkNotNull(fileAccess.readFile(File(saveDir, filename))) {
                "Cannot read save file: $filename"
            }
        }
        AppLogger.d(TAG, "readLocalSave($saveFolderName): read ${result.size}/${files.size} files")
        return result
    }

    /**
     * Write save files to the local game directory (or staging directory).
     * Creates the save folder if it doesn't exist.
     */
    suspend fun writeLocalSave(saveFolderName: String, files: Map<String, ByteArray>): Boolean {
        requireSafeName(saveFolderName)
        return mutationLock.withLock { writeFiles(resolveLocation(), saveFolderName, files) }
    }

    private suspend fun writeFiles(location: SaveLocation, saveFolderName: String, files: Map<String, ByteArray>): Boolean {
        val (fileAccess, basePath) = location
        val saveDir = File(basePath, saveFolderName)

        files.keys.forEach(::requireSafeName)
        require(files.isNotEmpty()) { "No save files to write" }

        // Ensure directory exists
        val mkdirsResult = fileAccess.mkdirs(saveDir)
        AppLogger.d(
            TAG,
            "writeLocalSave($saveFolderName): mkdirs=${if (mkdirsResult) "created" else "already exists or failed"}"
        )

        // Write each file atomically (temp file then rename)
        for ((filename, data) in files) {
            val targetFile = File(saveDir, filename)
            val tempFile = File(saveDir, "$filename.sdvsync_tmp")

            // Never adopt an orphan from a previous interrupted operation.
            check(!fileAccess.exists(tempFile)) { "A previous save write needs recovery" }
            // Write to temp file
            if (!fileAccess.writeFile(tempFile, data)) {
                AppLogger.e(TAG, "writeLocalSave: temp write failed for $filename (${data.size} bytes)")
                return false
            }

            // Rename temp to target (atomic on same filesystem)
            if (!fileAccess.renameFile(tempFile, targetFile)) {
                AppLogger.w(TAG, "writeLocalSave: rename failed for $filename, falling back to direct write")
                check(fileAccess.deleteFile(tempFile)) { "Cannot clear staged save file" }
                if (!fileAccess.writeFile(targetFile, data)) {
                    AppLogger.e(TAG, "writeLocalSave: direct write also failed for $filename")
                    return false
                }
            }
            if (fileAccess.readFile(targetFile)?.contentEquals(data) != true) return false
        }

        AppLogger.d(TAG, "writeLocalSave($saveFolderName): wrote ${files.size} files successfully")
        return true
    }

    /**
     * Check if save directory exists and is accessible.
     */
    suspend fun isSaveDirectoryAccessible(): Boolean {
        val (fileAccess, basePath) = resolveLocation()
        return fileAccess.exists(File(basePath))
    }

    internal fun requireSafeName(name: String) {
        require(
            name.isNotBlank() &&
                name != "." &&
                name != ".." &&
                '/' !in name &&
                '\\' !in name &&
                '\u0000' !in name
        ) { "Invalid save file name" }
    }
}

data class LocalSave(val folderName: String, val metadata: SaveMetadata, val directory: File)

data class SaveLocation(val fileAccess: FileAccessStrategy, val basePath: String)
