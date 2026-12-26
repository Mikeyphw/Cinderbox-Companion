package com.sdvsync.mods.api

/** Standard Nexus exact-file page; no extension-specific parameters or credentials. */
object NexusBrowserHandoff {
    private val positiveId = Regex("[1-9][0-9]{0,11}")
    private val canonical = Regex("https://www\\.nexusmods\\.com/stardewvalley/mods/([1-9][0-9]{0,11})[?]tab=files&file_id=([1-9][0-9]{0,11})&nmm=1")

    fun createUrl(modId: String, fileId: String): String? {
        if (!positiveId.matches(modId) || !positiveId.matches(fileId)) return null
        return "https://www.nexusmods.com/stardewvalley/mods/$modId" +
            "?tab=files&file_id=$fileId&nmm=1"
    }

    fun isCanonical(url: String): Boolean = canonical.matches(url)
}
