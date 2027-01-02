package com.sdvsync.mods

import com.sdvsync.mods.models.ContentPackFor
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModDependency
import com.sdvsync.mods.models.ModManifest
import org.junit.Assert.*
import org.junit.Test

class ImportDependencyPolicyTest {
    private fun manifest(id: String, version: String = "1.0.0",
                         deps: List<ModDependency> = emptyList(), pack: ContentPackFor? = null) =
        ModManifest(id, "Fixture", version, id, "", dependencies = deps, contentPackFor = pack)

    private fun change(m: ModManifest, folder: String = m.uniqueID) =
        ModReviewChange(m.name, m.uniqueID, folder, "ADD", 1, 0, 0)

    private fun installed(m: ModManifest, enabled: Boolean = true) =
        InstalledMod(m, if (enabled) m.uniqueID else ".${m.uniqueID}", "/mods/${m.uniqueID}", enabled)

    @Test fun importsProviderAndContentPackTogetherIgnoringLoaderAndOptionalRequirements() {
        val host = manifest("Host.Mod", "2.0.0")
        val pack = manifest("Pack.Mod", pack = ContentPackFor("host.mod", "2.0.0"),
            deps = listOf(ModDependency("SMAPI", "99.0.0"), ModDependency("Optional.Mod", isRequired = false)))
        assertNull(ImportDependencyPolicy.block(emptyList(), listOf(pack, host), listOf(change(pack), change(host))))
        assertNotNull(ImportDependencyPolicy.block(emptyList(), listOf(pack), listOf(change(pack))))
        assertNotNull(ImportDependencyPolicy.block(listOf(installed(host, false)), listOf(pack), listOf(change(pack))))
    }

    @Test fun downgradeCannotBreakExistingEnabledDependent() {
        val old = manifest("Host.Mod", "1.0.0")
        val newer = manifest("Host.Mod", "2.0.0")
        val pack = manifest("Pack.Mod", pack = ContentPackFor("Host.Mod", "2.0.0"))
        assertNotNull(ImportDependencyPolicy.block(listOf(installed(newer), installed(pack)),
            listOf(old), listOf(change(old))))
        assertNull(ImportDependencyPolicy.block(listOf(installed(old)), listOf(newer), listOf(change(newer))))
    }

    @Test fun disabledImportCanBeStagedWithoutEnablingItsMissingDependency() {
        val disabled = manifest("Pack.Mod", pack = ContentPackFor("Missing.Mod"))
        assertNull(ImportDependencyPolicy.block(emptyList(), listOf(disabled), listOf(change(disabled, ".Pack.Mod"))))
    }
}
