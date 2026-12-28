package com.sdvsync.fileaccess

import com.sdvsync.BuildConfig
import com.sdvsync.local.LocalFolderPreview
import com.sdvsync.local.LocalFolderReadPolicy
import com.sdvsync.local.PlatformStoragePaths
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption

/**
 * New, narrow read-only IPC surface. Save IPC remains confined to PrivilegedSavePaths.
 * No absolute path arguments, arbitrary file reads, or write operations are accepted.
 */
internal object PrivilegedLocalRead {
    const val MAX_MANIFEST_BYTES = 262_144
    const val MAX_LIST_BYTES = 128 * 1024
    private const val BASE = "/storage/emulated/0/StardewValley/desktop"

    fun target(destination: String, relative: String, manifest: Boolean = false): File {
        require(!BuildConfig.CBNX_LAB) { "Private lab has no privileged storage access" }
        val kind = LocalFolderReadPolicy.Destination.valueOf(destination)
        require(relative.length <= 2048 && (relative.isEmpty() ||
            relative.split('/').all(LocalFolderPreview::validName)))
        if (manifest) require(kind == LocalFolderReadPolicy.Destination.MODS &&
            relative.endsWith("/manifest.json") && relative.count { it == '/' } in 1..24)
        else require(relative.count { it == '/' } < 24 &&
            (kind == LocalFolderReadPolicy.Destination.MODS || relative.isEmpty()))
        val root = File(BASE, kind.leaf)
        return if (relative.isEmpty()) root else File(root, relative)
    }

    private fun checked(destination: String, relative: String, manifest: Boolean = false): File =
        target(destination, relative, manifest).also {
            require(PlatformStoragePaths.inspect(it).safe && !Files.isSymbolicLink(it.toPath()))
        }

    fun list(destination: String, relative: String): Array<String> {
        val dir = checked(destination, relative)
        require(Files.isDirectory(dir.toPath(), NOFOLLOW_LINKS))
        var bytes = 0
        return Files.newDirectoryStream(dir.toPath()).use { stream ->
            buildList {
                for (entry in stream) {
                    val name = entry.fileName.toString()
                    require(size < LocalFolderPreview.MAX_CHILDREN)
                    bytes += name.toByteArray(Charsets.UTF_8).size + 8
                    require(bytes <= MAX_LIST_BYTES)
                    val kind = when {
                        Files.isDirectory(entry, NOFOLLOW_LINKS) -> "D"
                        Files.isRegularFile(entry, NOFOLLOW_LINKS) -> "F"
                        else -> "X"
                    }
                    add("$kind|$name")
                }
            }.toTypedArray()
        }
    }

    fun manifest(destination: String, relative: String): ByteArray {
        val file = checked(destination, relative, manifest = true)
        require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
        return Files.newInputStream(file.toPath(), StandardOpenOption.READ, NOFOLLOW_LINKS).use { input ->
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (output.size() <= MAX_MANIFEST_BYTES) {
                val count = input.read(buffer, 0, minOf(buffer.size, MAX_MANIFEST_BYTES + 1 - output.size()))
                if (count < 0) break
                require(count > 0)
                output.write(buffer, 0, count)
            }
            require(output.size() <= MAX_MANIFEST_BYTES)
            output.toByteArray()
        }
    }

    fun decode(entries: List<String>): List<LocalFolderPreview.Child>? {
        if (entries.size > LocalFolderPreview.MAX_CHILDREN ||
            entries.sumOf { it.toByteArray(Charsets.UTF_8).size + 4 } > MAX_LIST_BYTES) return null
        return entries.map {
            require(it.length >= 2 && it[1] == '|' && it[0] in "DFX")
            LocalFolderPreview.Child(it.substring(2), it[0] == 'D', it[0] != 'X')
        }
    }
}
