package com.sdvsync.mods

import com.sdvsync.local.PlatformStoragePaths
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** Exact root config.json, never a caller-selected relative file. */
internal object ModConfigBytes {
    const val MAX = 1_048_576
    fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    /** Metadata only; inaccessible, ambiguous and unsafe entries are unknown, not absent. */
    fun present(folder: File): Boolean? = runCatching {
        val file = File(folder, "config.json")
        when {
            Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) -> true
            Files.notExists(file.toPath(), NOFOLLOW_LINKS) -> false
            else -> null
        }
    }.getOrNull()
    fun read(folder: File): ByteArray? {
        require(PlatformStoragePaths.inspect(folder).safe && Files.isDirectory(folder.toPath(), NOFOLLOW_LINKS))
        val candidates = requireNotNull(folder.listFiles()).filter { it.name.equals("config.json", true) }
        require(candidates.size <= 1 && candidates.all { it.name == "config.json" })
        val file = File(folder, "config.json")
        if (Files.notExists(file.toPath(), NOFOLLOW_LINKS)) return null
        require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && PlatformStoragePaths.inspect(file).safe)
        val before = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        require(before.size() in 0..MAX.toLong())
        val bytes = Files.newInputStream(file.toPath(), READ, NOFOLLOW_LINKS).use { stream ->
            val result = ByteArray(before.size().toInt())
            java.io.DataInputStream(stream).readFully(result)
            require(stream.read() == -1); result
        }
        val after = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        check(before.size() == after.size() && before.fileKey() == after.fileKey() &&
            before.lastModifiedTime() == after.lastModifiedTime()) { "Config changed while reading" }
        return bytes
    }
}
