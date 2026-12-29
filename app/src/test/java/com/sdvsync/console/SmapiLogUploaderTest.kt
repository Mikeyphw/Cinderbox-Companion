package com.sdvsync.console

import org.junit.Assert.*
import org.junit.Test

class SmapiLogUploaderTest {
    private val id = "a".repeat(32)
    @Test fun acceptsOnlyCanonicalSmapiLogRedirect() {
        assertEquals("https://smapi.io/log/$id", SmapiLogUploader.shareUrl("/log/$id"))
        assertEquals("https://smapi.io/log/$id", SmapiLogUploader.shareUrl("https://smapi.io/log/$id"))
        listOf(null, "/log", "https://example.org/log/$id", "http://smapi.io/log/$id",
            "/log/$id?raw=true", "https://smapi.io:8443/log/$id", "/log/not-an-id")
            .forEach { assertTrue(runCatching { SmapiLogUploader.shareUrl(it) }.isFailure) }
    }
}
