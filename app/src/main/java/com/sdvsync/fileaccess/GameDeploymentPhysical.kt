package com.sdvsync.fileaccess

import com.sdvsync.local.PlatformStoragePaths
import java.io.File
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** Physical, absent-target-only deployment. No process/UI or app-private journal access.
 * Production constructs this ONLY for the fixed Cinderbox GameFiles destination.
 */
internal class GameDeploymentPhysical(private val target: File) {
    companion object {
        const val MAGIC = 0x43424731
        const val MAX_BYTES = 8L * 1024 * 1024 * 1024
        const val MARKER = ".cinderbox-download.session"
        fun digest(root: File): String {
            require(PlatformStoragePaths.inspect(root).safe)
            val md = MessageDigest.getInstance("SHA-256")
            val nodes = ArchiveWire.nodes(root)
            require(nodes.isNotEmpty())
            val budget = ArchiveWire.Budget(MAX_BYTES)
            fun text(value: String) { md.update(value.toByteArray(Charsets.UTF_8)); md.update(0) }
            for (node in nodes) {
                val file = File(root, node.path)
                val size = if (node.directory) 0L else Files.size(file.toPath())
                budget.add(size)
                text(node.path); text(if (node.directory) "D" else "F"); text(size.toString())
                if (!node.directory) Files.newInputStream(file.toPath(), READ, NOFOLLOW_LINKS).use { input ->
                    val buffer = ByteArray(65536)
                    var left = size
                    while (left > 0) {
                        val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                        require(n > 0); md.update(buffer, 0, n); left -= n
                    }
                    require(input.read() == -1)
                }
            }
            require(ArchiveWire.nodes(root) == nodes) { "Game tree changed during hashing" }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
        fun exists(file: File): Boolean {
            if (Files.exists(file.toPath(), NOFOLLOW_LINKS)) return true
            check(Files.notExists(file.toPath(), NOFOLLOW_LINKS)) { "GameFiles state unknown" }
            return false
        }
    }

    private val parent get() = requireNotNull(target.parentFile)
    fun identity(): String {
        require(target.name == "GameFiles" && parent.name == "desktop")
        require(PlatformStoragePaths.inspect(parent).safe &&
            Files.isDirectory(parent.toPath(), NOFOLLOW_LINKS) && parent.canRead() && parent.canWrite())
        require(PlatformStoragePaths.inspect(target).safe && !Files.isSymbolicLink(target.toPath()))
        val attributes = Files.readAttributes(parent.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        val key = requireNotNull(attributes.fileKey()).toString()
        require(key.isNotBlank() && key.length <= 1024)
        return parent.canonicalPath + "|" + key
    }

    private fun stage(token: String): File {
        require(ArchiveWire.validId(token))
        return File(parent, ".GameFiles.cinderbox-m24-stage-$token").also {
            require(PlatformStoragePaths.inspect(it).safe && !Files.isSymbolicLink(it.toPath()))
        }
    }

    private fun verifyOwned(folder: File, token: String, expected: String) {
        require(Files.isDirectory(folder.toPath(), NOFOLLOW_LINKS))
        val marker = File(folder, MARKER)
        require(Files.isRegularFile(marker.toPath(), NOFOLLOW_LINKS) && marker.length() == token.length.toLong())
        require(marker.readText() == token && digest(folder) == ArchiveWire.hash(expected)) {
            "Published/staged game bytes do not match the verified download"
        }
    }

    fun published(key: String, token: String, expected: String): Boolean {
        require(identity() == key)
        if (!exists(target)) return false
        require(!exists(stage(token))) { "Conflicting game stage and destination" }
        verifyOwned(target, token, expected)
        return true
    }

    private fun owner(token: String): File = File(parent, ".GameFiles.cinderbox-privileged-owner-$token").also {
        require(ArchiveWire.validId(token) && PlatformStoragePaths.inspect(it).safe && !Files.isSymbolicLink(it.toPath()))
    }

    private fun ownsStage(token: String): Boolean {
        val marker = owner(token)
        return Files.isRegularFile(marker.toPath(), NOFOLLOW_LINKS) &&
            marker.length() == token.length.toLong() && marker.readText() == token
    }

    private fun quarantine(token: String): File = File(parent, ".GameFiles.cinderbox-privileged-partial-$token").also {
        require(PlatformStoragePaths.inspect(it).safe && !Files.isSymbolicLink(it.toPath()))
    }

    // 0 absent, 1 complete owned stage, 2 published, 3 owned interrupted stage.
    // Never classify a changed or unreadable live target as a retryable stage.
    fun status(key: String, token: String, expected: String): Int {
        if (published(key, token, expected)) return 2
        val staged = stage(token)
        if (!exists(staged)) return 0
        require(ownsStage(token) && Files.isDirectory(staged.toPath(), NOFOLLOW_LINKS)) {
            "Unowned GameFiles staging conflict"
        }
        if (runCatching { verifyOwned(staged, token, expected) }.isSuccess) return 1
        require(!exists(quarantine(token))) { "Previous partial GameFiles transfer retained; manual review needed" }
        return 3
    }

    /** A lost response is reconciled by published(), never by replacing a target.
     * A complete preserved sibling can be promoted; an owned partial may be quarantined once.
     */
    fun publish(key: String, token: String, expected: String, input: DataInputStream?,
                retryPartial: Boolean = false, beforeRename: () -> Unit) {
        require(identity() == key && !exists(target))
        val staged = stage(token)
        if (retryPartial) {
            require(status(key, token, expected) == 3 && input != null)
            // Retain the incomplete tree in an exclusive sibling. No recursive
            // removal, and only one retry may reserve additional storage.
            Files.move(staged.toPath(), quarantine(token).toPath())
        }
        if (!exists(staged)) {
            requireNotNull(input)
            val marker = owner(token)
            if (!exists(marker)) java.nio.channels.FileChannel.open(marker.toPath(),
                java.nio.file.StandardOpenOption.CREATE_NEW, java.nio.file.StandardOpenOption.WRITE, NOFOLLOW_LINKS).use { channel ->
                val bytes = java.nio.ByteBuffer.wrap(token.toByteArray(Charsets.UTF_8))
                while (bytes.hasRemaining()) channel.write(bytes)
                channel.force(true)
            }
            require(ownsStage(token))
            ArchiveWire.readTree(input, staged, ArchiveWire.Budget(MAX_BYTES), durable = true)
        }
        if (input != null) ArchiveWire.requireEnd(input)
        require(ownsStage(token))
        verifyOwned(staged, token, expected)
        beforeRename()
        require(identity() == key && !exists(target))
        // Same-parent rename on Android; no replacement option. Do not use
        // ATOMIC_MOVE, which may replace an existing target on Unix.
        Files.move(staged.toPath(), target.toPath())
        check(published(key, token, expected))
        // Ownership stamp is no longer needed after exact publication; a lost
        // reply is proven by the actual published tree and private journal.
        if (ownsStage(token)) Files.deleteIfExists(owner(token).toPath())
    }
}
