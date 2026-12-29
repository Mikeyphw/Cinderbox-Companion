package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModProfile
import java.security.MessageDigest
import java.util.Locale

/** Offline SMAPI-manifest dependency audit. No network or mutation. */
data class ModCompatibilityIssue(val mod: String, val message: String, val blocking: Boolean, val uniqueId: String? = null)

data class ModProfileStep(val uniqueId: String, val name: String, val fromFolder: String,
                          val toFolder: String, val enable: Boolean)

data class ModProfilePreview(val fingerprint: String, val steps: List<ModProfileStep>,
                             val issues: List<ModCompatibilityIssue>) {
    val blockers: List<ModCompatibilityIssue> get() = issues.filter { it.blocking }
}

object ModCompatibility {
    private fun id(value: String) = value.lowercase(Locale.ROOT)
    private val versionPattern = Regex("^[0-9]+(\\.[0-9]+){0,3}([.-][a-zA-Z0-9.-]+)?$")

    /** Returns null for unparseable versions: never guess that a dependency is safe. */
    fun atLeast(current: String, minimum: String): Boolean? {
        if (!versionPattern.matches(current) || !versionPattern.matches(minimum)) return null
        fun parts(value: String): List<Int>? {
            val numeric = value.takeWhile { it.isDigit() || it == '.' }.split('.')
            return numeric.map { it.toIntOrNull() ?: return null }.let { it + List(4 - it.size) { 0 } }
        }
        val a = parts(current) ?: return null
        val b = parts(minimum) ?: return null
        for (i in 0..3) {
            if (a[i] != b[i]) return a[i] > b[i]
        }
        val currentSuffix = current.dropWhile { it.isDigit() || it == '.' }
        val minimumSuffix = minimum.dropWhile { it.isDigit() || it == '.' }
        // Matching numeric components but differing prerelease identifiers are ambiguous.
        if (currentSuffix.isNotEmpty() && minimumSuffix.isNotEmpty() &&
            currentSuffix != minimumSuffix) return null
        return minimumSuffix.isNotEmpty() || currentSuffix.isEmpty()
    }

    fun fingerprint(mods: List<InstalledMod>): String {
        val entries = mods.map { mod ->
            val manifest = mod.manifest
            val deps = manifest.dependencies.map {
                listOf(id(it.uniqueID), it.minimumVersion.orEmpty(), it.isRequired.toString())
                    .joinToString(":" )
            }.sorted().joinToString(";")
            listOf(id(manifest.uniqueID), mod.folderName, mod.enabled.toString(),
                   manifest.version, manifest.minimumApiVersion.orEmpty(),
                   manifest.contentPackFor?.uniqueID.orEmpty(),
                   manifest.contentPackFor?.minimumVersion.orEmpty(), deps)
                .joinToString("\\u0000")
        }.sorted().joinToString("\\u000a")
        val bytes = MessageDigest.getInstance("SHA-256").digest(entries.toByteArray(Charsets.UTF_8))
        val alphabet = "0123456789abcdef"
        return buildString(bytes.size * 2) {
            for (byte in bytes) {
                val value = byte.toInt() and 255
                append(alphabet[value ushr 4]); append(alphabet[value and 15])
            }
        }
    }

    /** Evaluate the proposed enabled set, not merely currently enabled mods. */
    fun audit(mods: List<InstalledMod>, enabledIds: Set<String> =
        mods.filter { it.enabled }.map { id(it.manifest.uniqueID) }.toSet()): List<ModCompatibilityIssue> {
        val installed = mods.groupBy { id(it.manifest.uniqueID) }
        val enabled = enabledIds.map(::id).toSet()
        val issues = mutableListOf<ModCompatibilityIssue>()
        for ((key, copies) in installed) {
            if (copies.size > 1) issues += ModCompatibilityIssue(copies.first().manifest.name,
                "Duplicate SMAPI UniqueID: $key", true, key)
        }
        for (mod in mods) {
            val manifest = mod.manifest
            if (id(manifest.uniqueID) !in enabled) continue
            val required = ModDependencyPolicy.dependencies(manifest).filter { it.isRequired }
                .map { Triple(it.uniqueID, it.minimumVersion, "dependency") } +
                listOfNotNull(ModDependencyPolicy.contentPackFor(manifest)?.let {
                    Triple(it.uniqueID, it.minimumVersion, "content-pack provider")
                })
            for ((requiredId, version, role) in required) {
                val provider = installed[id(requiredId)]?.singleOrNull()
                when {
                    provider == null -> issues += ModCompatibilityIssue(manifest.name,
                        "Missing or duplicate $role: $requiredId", true, manifest.uniqueID)
                    id(provider.manifest.uniqueID) !in enabled -> issues += ModCompatibilityIssue(manifest.name,
                        "Disabled $role: $requiredId", true, manifest.uniqueID)
                    version != null -> when (atLeast(provider.manifest.version, version)) {
                        false -> issues += ModCompatibilityIssue(manifest.name,
                            "$role $requiredId requires $version (installed ${provider.manifest.version})", true, manifest.uniqueID)
                        null -> issues += ModCompatibilityIssue(manifest.name,
                            "Cannot compare $role version: $requiredId (${provider.manifest.version} vs $version)", true, manifest.uniqueID)
                        true -> Unit
                    }
                }
            }

        }
        return issues.distinct()
    }

    fun preview(mods: List<InstalledMod>, profile: ModProfile, compatibilityAdvisory: Boolean = false): ModProfilePreview {
        val target = profile.enabledModIds.map(::id).toSet()
        val currentById = mods.groupBy { id(it.manifest.uniqueID) }
        val errors = (target - currentById.keys).sorted().map { missing ->
            ModCompatibilityIssue(profile.name, "Profile references missing mod: $missing", !compatibilityAdvisory)
        }
        val pathIssues = mods.filterNot { ModTreePaths.valid(it.folderName) }.map {
            ModCompatibilityIssue(it.manifest.name, "Unsafe folder path: expected a valid Mods-relative path", true)
        }.toMutableList()
        val steps = mods.filter { it.enabled != (id(it.manifest.uniqueID) in target) }
            .mapNotNull { mod ->
                val enable = id(mod.manifest.uniqueID) in target
                val name = mod.folderName
                // Invalid inventory paths are reported even when no rename can be constructed.
                if (!ModTreePaths.valid(name)) return@mapNotNull null
                if (ModTreePaths.hiddenParent(name)) {
                    pathIssues += ModCompatibilityIssue(mod.manifest.name, "Hidden category; enable the category manually first", true)
                    return@mapNotNull null
                }
                val destination = runCatching { ModTreePaths.toggle(name, enable) }.getOrNull()
                if (destination == null || destination == name) {
                    pathIssues += ModCompatibilityIssue(mod.manifest.name, "Unsafe folder rename", true)
                    null
                } else ModProfileStep(mod.manifest.uniqueID, mod.manifest.name, name, destination, enable)
            }.sortedWith(compareBy<ModProfileStep> { it.enable }.thenBy { it.uniqueId })
        // Use the same case-folded, ancestor-aware collision rules as the transaction.
        // A destination occupied by another source is not a valid rename either.
        val occupiedAndDestinations = mods.map { it.folderName } + steps.map { it.toFolder }
        val nameIssues = if (!ModTreePaths.disjoint(occupiedAndDestinations)) {
            listOf(ModCompatibilityIssue(profile.name, "Destination folder collision or overlapping mod paths", true))
        } else emptyList()
        return ModProfilePreview(fingerprint(mods), steps,
            (errors + nameIssues + pathIssues + audit(mods, target).map { if (compatibilityAdvisory) it.copy(blocking = false) else it }).distinct())
    }
}
