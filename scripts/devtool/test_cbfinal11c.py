"""Display cache and explicit entire-log upload source contracts."""
from pathlib import Path
import unittest

MAIN = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def read(path): return (MAIN / path).read_text()

class Final11C(unittest.TestCase):
    def test_cache_only_display_not_transactions(self):
        manager = read("mods/ModFileManager.kt")
        self.assertIn("displayCache: Boolean = false", manager)
        self.assertIn("if (displayCache) displayManifestCache.parse", manager)
        display = manager.split("fun listInstalledModsForDisplay()", 1)[1].split("fun previewRemoval", 1)[0]
        # CB-MOD24 replaces the privileged display full-manifest path with
        # bounded evidence reconciliation. Neither display cache is a write witness.
        self.assertIn("backend.reconcileDisplayInventory(modsDir.absolutePath, prior, forceManifestRead, audit.paths)", display)
        self.assertIn("DirectInventoryObservation.observe(modsDir, prior, forceManifestRead, changedPaths, audit.paths, canScope)", display)
        strict = manager.split("fun observeInstalledModsForInstallReview", 1)[1].split("private fun parseMod", 1)[0]
        self.assertIn("scanInventoryForReview(", strict)
        self.assertNotIn("displayCache = true", strict)
        self.assertNotIn("reconcileDisplayInventory", strict)
        self.assertIn("recoverArchiveBatch()", display)
        self.assertIn("SHA-256", read("mods/LocalManifestCache.kt"))
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        self.assertIn("getAndSet(visible)", vm)
        reentry = vm.split("fun setLocalInventoryVisible", 1)[1].split("private fun reconcileInventoryChange", 1)[0]
        self.assertIn("loadInstalledMods(forceManifestRead = false, skipFresh = true)", reentry)
        self.assertIn("fileManager.warmDisplayInventory()", vm)
        self.assertIn("skipFresh && fileManager.cachedDisplayInventory()", vm)
        self.assertNotIn("inventoryEpoch++", reentry)
        self.assertNotIn("directModsState()", reentry)
        self.assertNotIn("inventoryRevision = -1L", reentry)
        self.assertIn("inventoryEpoch++", vm)
        self.assertIn("if (epoch == inventoryEpoch) observedRevision else -1L", vm)

    def test_sort_controls_are_cached_projection_only(self):
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        policy = read("mods/LocalModSortPolicy.kt")
        for method in ("setSortOrder", "setSortReversed", "setGroupBySort"):
            body = vm.split("fun " + method + "(", 1)[1].split("\n    }", 1)[0]
            self.assertIn("updateDisplayedMods()", body)
            self.assertIn("saveListPreferences()", body)
            self.assertNotIn("fileManager", body)
            self.assertNotIn("loadInstalledMods()", body)
            self.assertNotIn("selectedModIds = emptySet()", body)
        projection = vm.split("private fun updateDisplayedMods()", 1)[1]
        self.assertIn("Dispatchers.Default", projection)
        self.assertIn("LocalModSortPolicy.project(mods, state.installedMods", read("ui/viewmodels/LocalLibraryProjection.kt"))
        self.assertIn("sectionStarts = result.sectionStarts", projection)
        self.assertNotIn("fileManager", projection)
        for forbidden in ("java.io.File", "walk(", "listFiles(", "ModFileManager", "dataStore", "http"):
            self.assertNotIn(forbidden, policy)
        for screen in ("MyModsScreen", "ModManagerScreen"):
            ui = read("ui/screens/" + screen + ".kt")
            self.assertIn("LocalModSortControls(state, viewModel)", ui)
            self.assertIn("state.folderProjection.rows", ui)
        self.assertIn('Text("Filter & sort")', read("ui/screens/MyModsScreen.kt"))

    def test_fast_membership_and_recovery(self):
        manager = read("mods/ModFileManager.kt")
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        tx = read("mods/ModBulkTransaction.kt")
        control = read("ui/screens/LocalProfileControls.kt")
        preview = manager.split("fun previewMembership(", 1)[1].split("private fun commitLoadout", 1)[0]
        self.assertIn("cachedDisplayInventory()", preview)
        self.assertIn("?: profileInventoryReview(provider, ids).mods", preview)
        self.assertIn("displayRevision = snapshot?.revision", preview)
        commit = manager.split("private fun commitLoadout(", 1)[1].split("fun switchReviewedLoadout(", 1)[0]
        self.assertIn("cached?.revision == plan.displayRevision", commit)
        self.assertIn("physicalWitness(physical) == plan.filesystemWitness", commit)
        self.assertIn("AdvancedLoadoutPolicy.postimage(current, fresh.preview)", commit)
        self.assertNotIn("profileInventory(provider)", commit.split("applyOrganization", 1)[1])
        self.assertIn("physical.manifestFingerprints == physical.moves.map", manager)
        self.assertIn("PROFILE_TOGGLE", tx)
        self.assertIn("profileIdentity(directory, aggregate).first", tx)
        self.assertIn("profileRecoveryPending = selected.pending && !live", vm)
        self.assertIn("kotlinx.coroutines.NonCancellable", vm)
        self.assertIn("Profile selection metadata", vm)
        self.assertIn("model.recoverReviewedStorage(true)", control)
        self.assertIn("combinedClickable", read("ui/screens/LocalModInlineRow.kt"))
        self.assertIn("startModSelection", vm)
        self.assertIn("state.effectiveEnabled(mod)", read("ui/screens/LocalModInlineRow.kt"))
        self.assertIn("else pendingMembership[ModSelectionPolicy.normalized(mod.manifest.uniqueID)] ?: mod.enabled", vm)
        self.assertIn("rootProfile?.enabledModIds?.contains(ModSelectionPolicy.normalized(mod.manifest.uniqueID))", vm)

    def test_upload_only_full_bounded_log_and_fixed_endpoint(self):
        files = read("console/ConsoleLogFiles.kt")
        self.assertIn("readExactly(channel, 0, size.toInt())", files)
        self.assertIn("MAX_UPLOAD_BYTES", files)
        upload = read("console/SmapiLogUploader.kt")
        self.assertIn('https://smapi.io/log', upload)
        self.assertIn('.add("input", text)', upload)
        self.assertIn(".followRedirects(false)", upload)
        self.assertIn(".retryOnConnectionFailure(false)", upload)
        self.assertIn('target.host == "smapi.io"', upload)
        screen = read("ui/screens/SmapiConsoleScreen.kt")
        self.assertIn("Upload SMAPI log?", screen)
        self.assertIn("setPrimaryClip", screen)
        self.assertIn("engine.uploadCurrentLog(target)", screen)

if __name__ == "__main__": unittest.main()

