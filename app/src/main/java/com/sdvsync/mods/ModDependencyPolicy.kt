package com.sdvsync.mods

import com.sdvsync.mods.models.ModManifest
import com.sdvsync.mods.models.ModDependency
import java.util.Locale

/** The loader is not an installed mod dependency. Preserve manifest metadata, but never
 * let a SMAPI version or loader dependency contribute to local/planned mod states. */
object ModDependencyPolicy {
    fun isLoader(id: String): Boolean =
        id.trim().lowercase(Locale.ROOT) in setOf("smapi", "pathoschild.smapi")

    fun dependencies(manifest: ModManifest) = manifest.dependencies.filterNot { isLoader(it.uniqueID) }

    fun contentPackFor(manifest: ModManifest) = manifest.contentPackFor?.takeUnless { isLoader(it.uniqueID) }

    fun requirements(manifest: ModManifest): List<ModDependency> = dependencies(manifest) +
        listOfNotNull(contentPackFor(manifest)?.let { ModDependency(it.uniqueID, it.minimumVersion, true) })
}
