package com.sdvsync.ui.screens

/** Whole newline-terminated lines only, with bounded display memory. */
internal fun decodeLogTail(bytes: ByteArray, length: Int, startsMidFile: Boolean): List<String> {
    require(length in 0..bytes.size)
    var lines = String(bytes, 0, length, Charsets.UTF_8).split('\n')
    if (startsMidFile) lines = lines.drop(1)
    return lines.dropLast(1).takeLast(500).map { it.trimEnd('\r').take(4096) }
}

internal enum class LogLevel(val label: String) { ALL("All"), TRACE("Trace"), DEBUG("Debug"), INFO("Info"), WARN("Warn"), ERROR("Error") }

private val levelPattern = Regex("""\[(?:\d{2}:\d{2}:\d{2}\s+)?(TRACE|DEBUG|INFO|WARN|ERROR|ALERT)\b""", RegexOption.IGNORE_CASE)

internal fun logLevel(line: String): LogLevel? {
    val value = levelPattern.find(line)?.groupValues?.get(1)?.uppercase(java.util.Locale.ROOT)
    return when (value) {
        "TRACE" -> LogLevel.TRACE
        "DEBUG" -> LogLevel.DEBUG
        "INFO" -> LogLevel.INFO
        "WARN" -> LogLevel.WARN
        "ERROR", "ALERT" -> LogLevel.ERROR
        else -> null
    }
}

