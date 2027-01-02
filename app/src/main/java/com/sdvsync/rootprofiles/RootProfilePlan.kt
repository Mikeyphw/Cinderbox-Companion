package com.sdvsync.rootprofiles

import com.sdvsync.mods.AdvancedLoadoutPolicy
import com.sdvsync.mods.ModTreePaths
import com.sdvsync.mods.ModCompatibility
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModProfile
import java.nio.charset.StandardCharsets
import java.io.File
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import com.sdvsync.mods.ModManifestParser
import com.sdvsync.mods.models.ModManifest

/** The root protocol accepts only reviewed relative stock paths and logical IDs.
 * No arbitrary source/destination paths, shell commands, or root settings. */
internal data class RootProfilePlan(
    val profile: ModProfile,
    val rows: List<Pair<String, String>>,
    val automaticallyIncluded: Set<String>,
    val manifests: Map<String, ModManifest>
) {
    fun encode(): ByteArray = buildString {
        append("CBROOT04\t1\t").append(profile.id.lowercase(java.util.Locale.ROOT)).append('\n')
        rows.forEach { (id, path) -> append(id).append('\t').append(path).append('\n') }
    }.toByteArray(StandardCharsets.UTF_8).also { require(it.size <= 2 * 1024 * 1024) { "Root plan too large" } }

    /** ROOT05 binds each selected path to the exact verified manifest bytes.
     * A replaced folder or modified dependency declaration cannot be imported
     * under a stale logical ID. Requires direct stock manifest read access. */
    fun encodeVerified(): ByteArray {
        val root = File("/storage/emulated/0/StardewValley/desktop/Mods")
        val parser = ModManifestParser()
        return buildString {
            append("CBROOT04\t2\t").append(profile.id.lowercase(java.util.Locale.ROOT)).append('\n')
            rows.forEach { (id, path) ->
                val file = File(root, "$path/manifest.json")
                require(file.canonicalPath == file.absolutePath && file.isFile) { "Stock manifest changed: $id" }
                val bytes = file.inputStream().use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        require(out.size() + count <= 1024 * 1024) { "Manifest too large: $id" }
                        out.write(buffer, 0, count)
                    }
                    out.toByteArray()
                }
                require(parser.parse(bytes.toString(StandardCharsets.UTF_8)) == manifests[id]) {
                    "Stock manifest changed: $id — refresh local inventory"
                }
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
                append(id).append('\t').append(path).append('\t').append(digest).append('\n')
            }
        }.toByteArray(StandardCharsets.UTF_8).also { require(it.size <= 2 * 1024 * 1024) { "Root plan too large" } }
    }

    companion object {
        private val stockRoots = listOf("/storage/emulated/0", "/sdcard", "/storage/self/primary", "/data/media/0")
            .map { "$it/StardewValley/desktop/Mods/" }

        fun from(profile: ModProfile, inventory: List<InstalledMod>): RootProfilePlan {
            val profileId = profile.id.lowercase(java.util.Locale.ROOT)
            require(AdvancedLoadoutPolicy.validId(profileId) && profileId != "." && profileId != "..") { "Invalid profile ID" }
            val proposed = AdvancedLoadoutPolicy.plan(profile, inventory, includeRequired = true, omitMissing = false)
            require(proposed.missing.isEmpty() && proposed.ambiguous.isEmpty() && proposed.issues.isEmpty()) {
                (proposed.issues + proposed.missing.map { "Missing: $it" } + proposed.ambiguous.map { "Duplicate: $it" })
                    .distinct().take(5).joinToString("; ").ifBlank { "Root profile cannot resolve dependencies" }
            }
            val blockers = ModCompatibility.audit(inventory, AdvancedLoadoutPolicy.ids(proposed.target)).filter { it.blocking }
            require(blockers.isEmpty()) { blockers.take(5).joinToString("; ") { it.message } }
            val byId = inventory.groupBy { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }
            val rows = AdvancedLoadoutPolicy.ids(proposed.target).sorted().map { id ->
                require(AdvancedLoadoutPolicy.validId(id) && id != "." && id != "..") { "Invalid mod ID" }
                val mod = byId[id]?.singleOrNull() ?: error("Ambiguous local mod $id")
                val relative = mod.folderName
                require(ModTreePaths.valid(relative)) { "Unsafe mod folder $relative" }
                require(stockRoots.any { mod.folderPath.trimEnd('/') == it + relative }) {
                    "Root profiles require the stock Cinderbox desktop Mods inventory"
                }
                id to relative
            }
            require(rows.size <= ModTreePaths.MAX_MOD_FOLDERS && ModTreePaths.disjoint(rows.map { it.second })) {
                "Overlapping or duplicate mod folders"
            }
            return RootProfilePlan(profile, rows, proposed.included, rows.associate { (id, _) -> id to byId.getValue(id).single().manifest })
        }
    }
}
