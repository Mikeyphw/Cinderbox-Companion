package com.sdvsync.ui.screens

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

