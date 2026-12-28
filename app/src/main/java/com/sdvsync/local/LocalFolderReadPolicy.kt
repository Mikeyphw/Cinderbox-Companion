package com.sdvsync.local

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

/** Observation only. A permission flag, a failed stat, or a SAF read is never write authority. */
enum class LocalFolderState { READABLE, MISSING, UNAVAILABLE, UNSAFE }

object LocalFolderReadPolicy {
    enum class Destination(val leaf: String) { MODS("Mods"), GAME_FILES("GameFiles") }

    fun matchesTree(destination: Destination, authority: String?, documentId: String?): Boolean =
        authority == "com.android.externalstorage.documents" &&
            documentId == "primary:StardewValley/desktop/${destination.leaf}"

    fun state(folder: File): LocalFolderState {
        val safety = PlatformStoragePaths.inspect(folder)
        if (!safety.safe) return if (safety.accessUnavailable)
            LocalFolderState.UNAVAILABLE else LocalFolderState.UNSAFE
        return try {
            val attributes = Files.readAttributes(folder.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!attributes.isDirectory || attributes.isSymbolicLink) LocalFolderState.UNSAFE
            else {
                // Opening the listing matters: canRead()/exists() alone do not prove access.
                Files.newDirectoryStream(folder.toPath()).use { it.iterator().hasNext() }
                LocalFolderState.READABLE
            }
        } catch (_: NoSuchFileException) {
            // A missing result is trustworthy only when the immediate parent can be listed
            // and the target is independently confirmed absent (not an indeterminate stat).
            val parent = folder.parentFile ?: return LocalFolderState.UNAVAILABLE
            try {
                if (Files.notExists(folder.toPath(), NOFOLLOW_LINKS) &&
                    Files.newDirectoryStream(parent.toPath()).use { stream ->
                        var visited = 0
                        stream.none {
                            ++visited > 4096 || it.fileName.toString().equals(folder.name, ignoreCase = true)
                        }
                    }) LocalFolderState.MISSING else LocalFolderState.UNAVAILABLE
            } catch (_: Exception) { LocalFolderState.UNAVAILABLE }
        } catch (_: Exception) { LocalFolderState.UNAVAILABLE }
    }
}
