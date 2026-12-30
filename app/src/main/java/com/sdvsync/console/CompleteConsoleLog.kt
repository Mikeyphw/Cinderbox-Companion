package com.sdvsync.console

/** The full read must contain the exact observed prefix and tail, at their original offsets. */
internal data class CompleteConsoleLog(val source: String, val identity: String, val bytes: ByteArray) {
    fun verifiedBytes(observed: LogWindow): ByteArray {
        require(source == observed.source && identity == observed.identity &&
            bytes.size.toLong() >= observed.size) { "Log source changed; reopen upload confirmation" }
        fun matches(offset: Int, expected: ByteArray): Boolean =
            expected.indices.all { bytes[offset + it] == expected[it] }
        require(matches(0, observed.prefix) && matches(observed.start.toInt(), observed.bytes)) {
            "Log rotated or was rewritten; reopen upload confirmation"
        }
        return bytes
    }
}
