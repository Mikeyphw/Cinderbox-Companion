package com.sdvsync.mods.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CbNx01HandoffTest {
    @Test fun selectedModAndFileRemainInBrowserHandoff() {
        assertEquals(
            "https://www.nexusmods.com/stardewvalley/mods/123?tab=files&file_id=456&nmm=1",
            NexusBrowserHandoff.createUrl("123", "456")
        )
        for (bad in listOf("", "0", "-1", "1/2", "3?tab=posts", "9999999999999")) {
            assertNull(NexusBrowserHandoff.createUrl(bad, "456"))
            assertNull(NexusBrowserHandoff.createUrl("123", bad))
        }
        val url = requireNotNull(NexusBrowserHandoff.createUrl("123", "456"))
        assertEquals(true, NexusBrowserHandoff.isCanonical(url))
        for (bad in listOf(url + "&file_id=999", url + "#fragment", url + "&cinderbox_mode=nxm",
            url.replace("www.nexusmods.com", "www.nexusmods.com.evil.example"),
            url.replace("https://", "https://user@"), url.replace("123?", "0123?"))) {
            assertEquals(bad, false, NexusBrowserHandoff.isCanonical(bad))
        }
    }

    @Test fun onlyValidNxmMayStartDownload() {
        val now = 1794170000L
        val good = "nxm://stardewvalley/mods/123/files/456?key=abcDEF123-_.&expires=${now + 120}"
        val parsed = NxmUriPolicy.parse(good, now)
        assertNotNull(parsed)
        assertEquals("123", parsed?.modId)
        assertEquals("456", parsed?.fileId)
        for (bad in listOf(
            good.replace("stardewvalley", "skyrim"),
            good.replace("/files/456", "/files/456/other"),
            good.replace("/mods/123", "/mods/0"),
            good.replace("nxm:", "https:"),
            good.replace("key=abcDEF123-_.", "key="),
            good.replace("&expires=", "&key=other&expires="),
            good.replace("?key=", "?notkey="),
            good.replace("${now + 120}", "${now - 10}"),
            good.replace("${now + 120}", "${now + 8L * 24L * 3600L}"),
            "$good#trailing"
        )) assertNull(bad, NxmUriPolicy.parse(bad, now))
    }
    @Test fun userscriptStandardNxmWithEncodedKey() {
        val now = 1794170000L
        val parsed = NxmUriPolicy.parse(
            "nxm://stardewvalley/mods/123/files/456?key=a%2Bb%2Fc%3D&expires=${now + 120}&user_id=42", now
        )
        assertNotNull(parsed)
        assertEquals("a+b/c=", parsed?.key)
        assertEquals("456", parsed?.fileId)
    }

    @Test fun iceravenIsExplicitPreferredBrowserCandidate() {
        assertEquals("io.github.forkmaintainers.iceraven",
            NexusBrowserLauncher.compatibleBrowserPackages.first())
        assertEquals(true,
            NexusBrowserLauncher.compatibleBrowserPackages.contains("org.mozilla.firefox"))
    }
}
