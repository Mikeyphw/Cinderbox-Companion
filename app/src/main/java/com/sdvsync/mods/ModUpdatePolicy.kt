package com.sdvsync.mods

import com.sdvsync.mods.models.ModUpdateInfo
import java.util.Locale

/** Interpretation of an SMAPI candidate; unknown is not a clean up-to-date result. */
enum class UpdateAssessment { NEWER, CURRENT, INSTALLED_AHEAD, UNCOMPARABLE, UNKNOWN }

/** Pure metadata policy; never installs, downloads, or reads local mod files. */
object ModUpdatePolicy {
    // SMAPI accepts two to four numeric parts (the fourth is the platform release).
    private val format = Regex("^[0-9]+(?:\\.[0-9]+){1,3}(?:-[\\p{L}\\p{Nd}.-]+)?(?:\\+[\\p{L}\\p{Nd}.-]+)?$")
    private data class Parsed(val numbers: List<Int>, val prerelease: List<String>?)

    fun normalizedId(uniqueID: String): String {
        require(uniqueID.matches(Regex("[A-Za-z0-9_.-]{1,128}"))) { "Invalid SMAPI ID" }
        return uniqueID.lowercase(Locale.ROOT)
    }

    fun checkedCandidateVersion(version: String): String {
        require(version.length in 1..80 && version.isNotBlank() &&
            version.none { it.isISOControl() }) { "Invalid candidate version" }
        return version
    }

    private fun parse(raw: String): Parsed? {
        val trimmed = raw.trim()
        if (!format.matches(trimmed)) return null
        val withoutBuild = trimmed.substringBefore('+')
        val numberPart = withoutBuild.substringBefore('-')
        val parts = numberPart.split('.')
        if (parts.any { it.length > 1 && it[0] == '0' }) return null
        val numbers = parts.map { it.toIntOrNull() ?: return null }
        if (numbers.size > 4) return null
        val pre = withoutBuild.substringAfter('-', "").takeIf { it.isNotEmpty() }
            ?.split('.', '-')
        return Parsed(numbers + List(4 - numbers.size) { 0 }, pre)
    }

    private fun comparePre(a: List<String>?, b: List<String>?): Int {
        if (a == null && b != null) return 1
        if (a != null && b == null) return -1
        if (a == null || b == null) return 0
        for (i in 0 until minOf(a.size, b.size)) {
            val x = a[i]; val y = b[i]
            if (x == y) continue
            // Mirror SMAPI: the first differing segment determines precedence,
            // including numeric aliases and case-insensitive equal spellings.
            if (y.equals("unofficial", ignoreCase = true)) return 1
            if (x.equals("unofficial", ignoreCase = true)) return -1
            val xn = x.toIntOrNull(); val yn = y.toIntOrNull()
            return if (xn != null && yn != null) xn.compareTo(yn) else x.compareTo(y, ignoreCase = true)
        }
        return a.size.compareTo(b.size)
    }

    /** SMAPI compares dot/hyphen prerelease tags, with unofficial lower precedence. */
    fun compare(a: String, b: String): Int? {
        val left = parse(a) ?: return null
        val right = parse(b) ?: return null
        for (i in 0..3) {
            val cmp = left.numbers[i].compareTo(right.numbers[i])
            if (cmp != 0) return cmp
        }
        return comparePre(left.prerelease, right.prerelease)
    }

    fun assess(installed: String, candidate: String?): UpdateAssessment {
        if (candidate.isNullOrBlank()) return UpdateAssessment.UNKNOWN
        if (installed == candidate) return UpdateAssessment.CURRENT
        val cmp = compare(candidate, installed) ?: return UpdateAssessment.UNCOMPARABLE
        return when {
            cmp > 0 -> UpdateAssessment.NEWER
            cmp < 0 -> UpdateAssessment.INSTALLED_AHEAD
            else -> UpdateAssessment.CURRENT
        }
    }

    /** Ignore only the exact candidate version of this specific normalized mod ID. */
    fun isIgnored(candidate: ModUpdateInfo, ignored: Map<String, String>): Boolean =
        ignored[normalizedId(candidate.uniqueID)] == candidate.latestVersion

    fun actionable(raw: Map<String, ModUpdateInfo>, ignored: Map<String, String>): Map<String, ModUpdateInfo> =
        raw.filterValues { item ->
            assess(item.installedVersion, item.latestVersion) == UpdateAssessment.NEWER &&
                !isIgnored(item, ignored)
        }

    fun ignored(raw: Map<String, ModUpdateInfo>, ignored: Map<String, String>): Map<String, ModUpdateInfo> =
        raw.filterValues { item ->
            assess(item.installedVersion, item.latestVersion) == UpdateAssessment.NEWER &&
                isIgnored(item, ignored)
        }
}
