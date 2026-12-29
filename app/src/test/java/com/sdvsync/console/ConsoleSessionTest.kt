package com.sdvsync.console

import org.junit.Assert.*
import org.junit.Test

class ConsoleSessionTest {
    private fun window(text: String, inode: String = "1", source: String = "Desktop ErrorLogs",
                       cap: Int = LogWindow.WINDOW): LogWindow {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val start = (bytes.size - cap).coerceAtLeast(0)
        return LogWindow(source, inode, 0, bytes.size.toLong(), start.toLong(),
            bytes.copyOfRange(0, minOf(bytes.size, LogWindow.PREFIX)), bytes.copyOfRange(start, bytes.size))
    }

    @Test fun appendsCompleteLinesAndNeverDuplicatesPollingOrPartialUtf8() {
        val tracker = ConsoleSessionTracker { "one" }
        val first = tracker.accept(window("one\npar"), 1).current
        assertEquals(listOf("one"), first.lines)
        assertEquals(first, tracker.accept(window("one\npar"), 2).current)
        assertEquals(listOf("one", "part 💚"), tracker.accept(window("one\npart 💚\n"), 3).current.lines)
        assertEquals(1L, tracker.current!!.startedAt)
    }

    @Test fun rotationByIdentityShrinkAndOverwriteArchivesTheOldSession() {
        var next = 0
        val tracker = ConsoleSessionTracker { "${++next}" }
        tracker.accept(window("aaa\n"), 1)
        val change = tracker.accept(window("bbb\n", "2"), 2)
        assertEquals(listOf("aaa"), change.closed!!.lines)
        assertEquals("2", change.current.id)
        val overwrite = tracker.accept(window("ccc\n", "2"), 3)
        assertEquals("Log rotated or rewritten", overwrite.closed!!.ended)
        assertEquals("3", overwrite.current.id)
        val shrink = tracker.accept(window("", "2"), 4)
        assertNotNull(shrink.closed)
        assertTrue(shrink.current.lines.isEmpty())
    }

    @Test fun copyTruncateRegrowthDetectedBeyondIdenticalPrefix() {
        val tracker = ConsoleSessionTracker()
        val header = "H".repeat(512) + "\n"
        tracker.accept(window(header + "old contents\n"), 1)
        val rewritten = tracker.accept(window(header + "new contents and longer\n"), 2)
        assertNotNull(rewritten.closed)
        assertEquals("new contents and longer", rewritten.current.lines.last())
    }

    @Test fun rollingWindowPreservesEarlierRowsAndReportsMissingOutput() {
        val tracker = ConsoleSessionTracker()
        val beginning = "a\nb\nc\n"
        val a = tracker.accept(window(beginning, cap = 4), 1)
        assertEquals(listOf("c"), a.current.lines)
        val b = tracker.accept(window(beginning + "d\ne\n", cap = 8), 2)
        assertNull(b.closed)
        assertEquals(listOf("c", "d", "e"), b.current.lines)
        val c = tracker.accept(window(beginning + "d\ne\n" + "z".repeat(600) + "\nf\n", cap = 4), 3)
        assertNull(c.closed)
        assertEquals(listOf("c", "d", "e", "f"), c.current.lines)
        assertEquals(2, c.current.gaps)
    }

    @Test fun initialMidLineWithoutNewlineDoesNotLeakFragmentOnNextPoll() {
        val tracker = ConsoleSessionTracker()
        tracker.accept(window("a".repeat(1000), cap = 40), 1)
        val result = tracker.accept(window("a".repeat(1000) + "\nready\n", cap = 47), 2)
        assertEquals(listOf("ready"), result.current.lines)
    }

    @Test fun boundedRetentionAndExplicitSourceChange() {
        val tracker = ConsoleSessionTracker()
        val lines = (0..4000).joinToString("\n", postfix = "\n")
        val first = tracker.accept(window(lines), 1).current
        assertEquals(ConsoleSessionTracker.MAX_LINES, first.lines.size)
        assertEquals("4000", first.lines.last())
        val changed = tracker.accept(window("new\n", source = "Selected document"), 2)
        assertEquals("Source changed", changed.closed!!.ended)
        assertEquals(listOf("new"), changed.current.lines)
        val retained = ConsoleSessionTracker.retain(List(3000) { "💚".repeat(2048) })
        assertTrue(retained.sumOf { it.toByteArray().size + 1 } <= ConsoleSessionTracker.MAX_TEXT_BYTES)
    }
}
