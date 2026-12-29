package com.sdvsync.console

import java.util.UUID

/** A consistent, bounded byte observation, not evidence that a game process is running. */
internal data class LogWindow(
    val source: String, val identity: String, val modifiedMs: Long,
    val size: Long, val start: Long, val prefix: ByteArray, val bytes: ByteArray
) {
    init {
        require(source.length in 1..128 && identity.length in 1..512)
        require(start >= 0 && size >= start && size - start == bytes.size.toLong())
        require(prefix.size <= PREFIX && prefix.size.toLong() <= size && bytes.size <= WINDOW)
    }
    companion object {
        const val WINDOW = 128 * 1024
        const val PREFIX = 512
    }
}

internal data class ConsoleSession(
    val id: String, val source: String, val startedAt: Long, val updatedAt: Long,
    val lines: List<String>, val gaps: Int = 0, val ended: String? = null, val trimmed: Boolean = false
)

/** Pure rotation and incremental complete-line logic. Identity changes always split sessions;
 * overlapping byte witnesses catch truncation/regrowth and same-size rewrites. */
internal class ConsoleSessionTracker(private val id: () -> String = { UUID.randomUUID().toString() }) {
    data class Result(val current: ConsoleSession, val closed: ConsoleSession? = null)
    private var previous: LogWindow? = null
    private var live: ConsoleSession? = null
    private var completeEnd = 0L
    private var discardLeading = false
    val current: ConsoleSession? get() = live

    fun end(reason: String): ConsoleSession? {
        val ended = live?.copy(ended = reason)
        live = null; previous = null; completeEnd = 0L; discardLeading = false
        return ended
    }

    private fun same(a: LogWindow, b: LogWindow): Boolean {
        if (a.source != b.source || a.identity != b.identity || b.size < a.size) return false
        val prefixCount = minOf(a.prefix.size, b.prefix.size)
        for (i in 0 until prefixCount) if (a.prefix[i] != b.prefix[i]) return false
        val from = maxOf(a.start, b.start)
        val to = minOf(a.size, b.size)
        if (from < to) for (i in 0 until (to - from).toInt()) {
            if (a.bytes[(from - a.start).toInt() + i] != b.bytes[(from - b.start).toInt() + i]) return false
        }
        return true
    }

    fun accept(next: LogWindow, now: Long): Result {
        val old = previous
        val closed = if (old != null && !same(old, next))
            end(if (old.source != next.source) "Source changed" else "Log rotated or rewritten") else null
        val first = live == null
        val gap = if (first) next.start > 0 else next.start > completeEnd
        if (first || gap) discardLeading = next.start > 0
        val begin = if (first || gap) next.start else completeEnd
        val offset = (begin - next.start).coerceIn(0, next.bytes.size.toLong()).toInt()
        val newline = next.bytes.indexOfLast { it == 10.toByte() }
        val added = mutableListOf<String>()
        if (newline >= offset) {
            val text = String(next.bytes, offset, newline + 1 - offset, Charsets.UTF_8)
            val rows = text.split('\n').dropLast(1)
            val complete = if (discardLeading) rows.drop(1) else rows
            added += complete.map { it.trimEnd('\r').take(MAX_LINE_CHARS) }
            completeEnd = next.start + newline + 1
            discardLeading = false
        } else if (first || gap) completeEnd = next.start
        val oldLive = live
        val combined = oldLive?.lines.orEmpty() + added
        val retained = retain(combined)
        val trimmed = oldLive?.trimmed == true || retained.size < combined.size
        val result = if (oldLive == null) ConsoleSession(id(), next.source, now, now, retained,
            if (gap) 1 else 0, trimmed = trimmed)
        else if (added.isEmpty() && !gap) oldLive
        else oldLive.copy(updatedAt = now, lines = retained, trimmed = trimmed, gaps = oldLive.gaps + if (gap) 1 else 0)
        previous = next; live = result
        return Result(result, closed)
    }

    companion object {
        const val MAX_LINE_CHARS = 4096
        const val MAX_LINES = 2000
        const val MAX_TEXT_BYTES = 256 * 1024
        fun retain(lines: List<String>): List<String> {
            var bytes = 0
            val result = ArrayList<String>()
            for (line in lines.asReversed()) {
                val safe = line.take(MAX_LINE_CHARS)
                val size = safe.toByteArray(Charsets.UTF_8).size + 1
                if (result.size >= MAX_LINES || bytes + size > MAX_TEXT_BYTES) break
                result += safe; bytes += size
            }
            return result.asReversed()
        }
    }
}
