package com.sdvsync.mods

import com.sdvsync.mods.models.ModManifest
import java.security.MessageDigest

/** Display-only content-addressed LRU. Every inventory refresh still observes the
 * current folder boundaries and manifest text; no timestamps or cache rows authorize writes.
 * Reuses parsing after renames, detects same-size/same-timestamp edits, and bounds memory. */
internal class LocalManifestCache(private val limit: Int = 12_000) {
    private data class Entry(val manifest: ModManifest?, val bytes: Int)
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var bytes = 0L

    @Synchronized fun parse(text: String, parser: (String) -> ModManifest?): ModManifest? {
        val raw = text.toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(raw)
        val key = buildString(digest.size * 2) {
            for (byte in digest) {
                val value = byte.toInt() and 0xff
                append("0123456789abcdef"[value ushr 4])
                append("0123456789abcdef"[value and 15])
            }
        }
        entries[key]?.let { return it.manifest }
        val parsed = parser(text)
        val cost = (raw.size * 4).coerceAtLeast(256)
        entries[key] = Entry(parsed, cost)
        bytes += cost
        while (entries.size > limit || bytes > 32L * 1024 * 1024) {
            val iterator = entries.entries.iterator()
            if (!iterator.hasNext()) break
            bytes -= iterator.next().value.bytes
            iterator.remove()
        }
        return parsed
    }
}
