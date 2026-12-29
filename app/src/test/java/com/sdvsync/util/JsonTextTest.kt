package com.sdvsync.util

import org.junit.Assert.*
import org.junit.Test

class JsonTextTest {
    @Test fun preservesQuotedCommentMarkersAndTrailingCommaText() {
        val input = """{"url":"https://example.test/a/*b*/#c","escaped":"a\"//b","value":",}", /* note */ "x":1,}"""
        val normalized = JsonText.comments(input, trailingCommas = true)
        assertTrue(normalized.contains("https://example.test/a/*b*/#c"))
        assertTrue(normalized.contains("""a\"//b"""))
        assertTrue(normalized.contains("\",}\""))
        assertFalse(normalized.contains("note"))
        assertTrue(normalized.endsWith("1 }"))
    }

    @Test fun preservesLineBreaksAndSeparatesTokens() {
        val input = "\uFEFF[1/*x*/2, // comment\r\n# more\r3]"
        val normalized = JsonText.comments(input)
        assertEquals(input.length, normalized.length)
        assertTrue(normalized.contains("1     2"))
        assertTrue(normalized.contains("\r\n"))
        assertTrue(normalized.endsWith("\r3]"))
    }

    @Test fun rejectsUnterminatedCommentOrString() {
        assertTrue(runCatching { JsonText.comments("/* never closed") }.isFailure)
        assertTrue(runCatching { JsonText.comments("\"never closed") }.isFailure)
    }
}
