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
        self.assertIn("displayCache = true", display)
        self.assertIn("recoverArchiveBatch()", display)
        self.assertIn("SHA-256", read("mods/LocalManifestCache.kt"))
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        self.assertIn("getAndSet(visible)", vm)
        reentry = vm.split("fun setLocalInventoryVisible", 1)[1].split("private fun reconcileInventoryChange", 1)[0]
        self.assertIn("cachedDisplayInventory()", reentry)
        self.assertNotIn("inventoryEpoch++", reentry)
        self.assertNotIn("directModsState()", reentry)
        self.assertNotIn("inventoryRevision = -1L", reentry)
        self.assertIn("inventoryEpoch++", vm)
        self.assertIn("if (epoch == inventoryEpoch) observedRevision else -1L", vm)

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
        self.assertIn("engine.uploadCurrentLog()", screen)

if __name__ == "__main__": unittest.main()

