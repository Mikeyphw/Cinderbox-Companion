package com.sdvsync.console

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import com.sdvsync.BuildConfig
import com.sdvsync.cinderbox.CinderboxLabBoundary
import com.sdvsync.cinderbox.CinderboxPaths
import com.sdvsync.local.PlatformStoragePaths
import java.io.*
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS

/** Fixed, narrow Cinderbox candidates. No arbitrary privileged paths or recursive walk. */
internal enum class ConsoleLogKind(val filename: String) {
    LIVE("SMAPI-latest.txt"), CRASH("SMAPI-crash.txt")
}

internal object ConsoleLogFiles {
    const val NAME = "SMAPI-latest.txt"
    const val CRASH = "SMAPI-crash.txt"
    val names = listOf(CRASH, NAME)
    fun source(location: Location, name: String): String =
        if (name == CRASH) "${location.label} ($CRASH)" else location.label
    fun priority(log: LogWindow): Int = if (log.source.endsWith("($CRASH)")) 1 else 0
    enum class Location(val label: String, val relative: String) {
        DESKTOP("Desktop ErrorLogs", "desktop/ErrorLogs"),
        ROOT("StardewValley ErrorLogs", "ErrorLogs"),
        LOADER("SMAPI ErrorLogs", "smapi-internal/ErrorLogs"),
        GAME("GameFiles ErrorLogs", "desktop/GameFiles/ErrorLogs"),
        CONFIG("Desktop config ErrorLogs", "desktop/.config/StardewValley/ErrorLogs"),
        GAME_CONFIG("GameFiles config ErrorLogs", "desktop/GameFiles/.config/StardewValley/ErrorLogs"),
        EXTERNAL("Cinderbox app files", "ErrorLogs"),
        EXTERNAL_DATA("Cinderbox app StardewValley", "StardewValley/ErrorLogs"),
        PRIVATE("Cinderbox private ErrorLogs", "ErrorLogs"),
        PRIVATE_DATA("Cinderbox private StardewValley", "StardewValley/ErrorLogs");
        private val scope: String get() = when (this) {
            EXTERNAL, EXTERNAL_DATA -> "external"
            PRIVATE, PRIVATE_DATA -> "private"
            else -> "layout"
        }
        fun labAllowed() = scope == "layout"
        fun folder(): File = when (scope) {
            "external" -> { require(!BuildConfig.CBNX_LAB); File("/storage/emulated/0/Android/data/com.game.cinderbox/files", relative) }
            "private" -> { require(!BuildConfig.CBNX_LAB); File("/data/user/0/com.game.cinderbox/files", relative) }
            else -> File(CinderboxPaths.ROOT_DIR, relative)
        }
        fun treeId(): String? = when (scope) {
            "external" -> "primary:Android/data/com.game.cinderbox/files/$relative"
            "private" -> null
            else -> "primary:StardewValley/$relative"
        }
    }

    const val MAX_UPLOAD_BYTES = 8 * 1024 * 1024
    private fun fixedFile(kind: ConsoleLogKind?): File? = (kind?.let { listOf(it.filename) } ?: names).map { File(Location.DESKTOP.folder(), it) }.firstOrNull { file ->
        runCatching {
            require(CinderboxLabBoundary.isPrivate(file))
            PlatformStoragePaths.inspect(file).safe && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)
        }.getOrDefault(false)
    }

    private fun openFixed(file: File): ParcelFileDescriptor {
        require(PlatformStoragePaths.inspect(file).safe && Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS))
        val fd = Os.open(file.path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0)
        return try { ParcelFileDescriptor.dup(fd) } finally { Os.close(fd) }
    }

    fun discover(kind: ConsoleLogKind? = null): LogWindow? {
        val file = fixedFile(kind) ?: return null
        return runCatching {
            ParcelFileDescriptor.AutoCloseInputStream(openFixed(file)).use { input ->
                window(input, source(Location.DESKTOP, file.name))
            }
        }.getOrNull()
    }

    /** Explicit upload only: a fixed read-only descriptor, never the trimmed console tail. */
    fun openUpload(kind: ConsoleLogKind? = null): ParcelFileDescriptor {
        require(!BuildConfig.CBNX_LAB)
        return openFixed(requireNotNull(fixedFile(kind)) { "No readable SMAPI log" })
    }

    fun completeUpload(input: FileInputStream): ByteArray = completeUpload(input, "").bytes

    fun completeUpload(input: FileInputStream, source: String): CompleteConsoleLog {
        val stat = Os.fstat(input.fd)
        require(OsConstants.S_ISREG(stat.st_mode)) { "Log is not a regular file" }
        val channel = input.channel
        val size = channel.size()
        require(size in 1L..MAX_UPLOAD_BYTES.toLong()) { "Log is empty or exceeds 8 MiB" }
        val bytes = readExactly(channel, 0, size.toInt())
        require(channel.size() == size && readExactly(channel, 0, bytes.size).contentEquals(bytes) &&
            channel.size() == size) { "Log changed during read; retry" }
        return CompleteConsoleLog(source, "${stat.st_dev}:${stat.st_ino}", bytes)
    }

    /** Read the prefix and a bounded tail from the same descriptor; reopen at every poll. */
    fun window(input: FileInputStream, source: String): LogWindow {
        val stat = Os.fstat(input.fd)
        require(OsConstants.S_ISREG(stat.st_mode)) { "Log is not a seekable regular file" }
        val channel = input.channel
        val size = channel.size()
        val start = (size - LogWindow.WINDOW).coerceAtLeast(0)
        val prefix = readExactly(channel, 0, minOf(size, LogWindow.PREFIX.toLong()).toInt())
        val bytes = readExactly(channel, start, (size - start).toInt())
        require(channel.size() >= size && readExactly(channel, 0, prefix.size).contentEquals(prefix)) { "Log changed during read" }
        // The prefix can overlap the tail on a small file: reject incoherent observations.
        val from = start.coerceAtMost(prefix.size.toLong()).toInt()
        if (start < prefix.size) for (i in from until prefix.size)
            require(prefix[i] == bytes[i - start.toInt()]) { "Log changed during read" }
        return LogWindow(source, "${stat.st_dev}:${stat.st_ino}", stat.st_mtime * 1000L, size, start, prefix, bytes)
    }

    private fun readExactly(channel: FileChannel, start: Long, count: Int): ByteArray {
        val buffer = ByteBuffer.allocate(count)
        channel.position(start)
        while (buffer.hasRemaining()) require(channel.read(buffer) > 0) { "Log changed during read" }
        return buffer.array()
    }

    /** A bounded binary response shared by the fixed Shizuku and root reader. */
    const val MAX_RESPONSE = LogWindow.WINDOW + LogWindow.PREFIX + 4096
    fun encode(result: LogWindow?): ByteArray = ByteArrayOutputStream().also { output ->
        DataOutputStream(output).use { out ->
            out.writeInt(1); out.writeBoolean(result != null)
            if (result != null) {
                out.writeUTF(result.source); out.writeUTF(result.identity); out.writeLong(result.modifiedMs)
                out.writeLong(result.size); out.writeLong(result.start)
                out.writeInt(result.prefix.size); out.write(result.prefix)
                out.writeInt(result.bytes.size); out.write(result.bytes)
            }
        }
    }.toByteArray().also { require(it.size <= MAX_RESPONSE) }

    fun decode(data: ByteArray): LogWindow? {
        require(data.size in 5..MAX_RESPONSE)
        DataInputStream(ByteArrayInputStream(data)).use { input ->
            require(input.readInt() == 1)
            if (!input.readBoolean()) { require(input.read() == -1); return null }
            val source = input.readUTF()
            require(Location.entries.any { location -> names.any { name -> ConsoleLogFiles.source(location, name) == source } })
            val identity = input.readUTF()
            val modified = input.readLong(); val size = input.readLong(); val start = input.readLong()
            fun bytes(max: Int): ByteArray {
                val n = input.readInt(); require(n in 0..max)
                return ByteArray(n).also(input::readFully)
            }
            val result = LogWindow(source, identity, modified, size, start, bytes(LogWindow.PREFIX), bytes(LogWindow.WINDOW))
            require(input.read() == -1)
            return result
        }
    }

    /** Binder has no caller-specified filename and cannot run in the isolated lab. */
    const val MAX_UPLOAD_RESPONSE = MAX_UPLOAD_BYTES + 4096

    fun encodeComplete(log: CompleteConsoleLog): ByteArray = ByteArrayOutputStream().also { buffer ->
        DataOutputStream(buffer).use { out ->
            out.writeInt(1); out.writeUTF(log.source); out.writeUTF(log.identity)
            out.writeInt(log.bytes.size); out.write(log.bytes)
        }
    }.toByteArray().also { require(it.size <= MAX_UPLOAD_RESPONSE) }

    fun decodeComplete(data: ByteArray): CompleteConsoleLog {
        require(data.size in 1..MAX_UPLOAD_RESPONSE)
        return DataInputStream(ByteArrayInputStream(data)).use { input ->
            require(input.readInt() == 1)
            val source = input.readUTF()
            require(names.any { source == ConsoleLogFiles.source(Location.DESKTOP, it) })
            val identity = input.readUTF()
            val size = input.readInt()
            require(size in 1..MAX_UPLOAD_BYTES)
            val bytes = ByteArray(size).also(input::readFully)
            require(input.read() == -1)
            CompleteConsoleLog(source, identity, bytes)
        }
    }

    fun privileged(kind: ConsoleLogKind? = null): ByteArray {
        require(!BuildConfig.CBNX_LAB)
        return encode(discover(kind))
    }
}
