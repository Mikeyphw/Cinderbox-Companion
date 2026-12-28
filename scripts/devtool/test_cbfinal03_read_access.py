"""Host regression contract for destination-scoped, read-only fallback."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
BASE = ROOT / "app/src/main/java/com/sdvsync"


def source(path):
    return (BASE / path).read_text(encoding="utf-8")


class LocalReadBoundary(unittest.TestCase):
    def test_save_methods_keep_original_boundary(self):
        svc = source("fileaccess/FileService.kt")
        self.assertIn("PrivilegedSavePaths.requireAllowed(File(path))", svc)
        self.assertIn("PrivilegedSavePaths.requireChild(File(path))", svc)
        self.assertIn("checkedChild(path)", svc.split("override fun writeFileChunk", 1)[1])
        self.assertIn("checkedChild(fromPath).renameTo(checkedChild(toPath))", svc)

    def test_privileged_reads_are_fixed_scoped_and_opt_in(self):
        reader = source("fileaccess/PrivilegedLocalRead.kt")
        self.assertIn('private const val BASE = "/storage/emulated/0/StardewValley/desktop"', reader)
        self.assertIn('relative.endsWith("/manifest.json")', reader)
        self.assertIn("destination == LocalFolderReadPolicy.Destination", source("local/LocalFolderPreview.kt"))
        self.assertIn("!BuildConfig.CBNX_LAB", reader)
        root = source("fileaccess/RootLocalReader.kt")
        self.assertIn('ProcessBuilder("su", "-c", script)', root)
        self.assertIn("RootShell.quote", root)
        self.assertIn("task.get(timeout", root)
        providers = source("local/CinderboxReadAccess.kt")
        self.assertIn("if (detector.isRootExplicitlyEnabled())", providers)
        self.assertIn("ShizukuFileAccess.localReadService()", providers)
        self.assertIn("Intent.FLAG_GRANT_READ_URI_PERMISSION", providers)
        self.assertNotIn("FLAG_GRANT_WRITE_URI_PERMISSION", providers)
        self.assertNotIn("writeFile(", providers)

    def test_preview_is_not_editable_inventory(self):
        preview = source("local/LocalFolderPreview.kt")
        self.assertIn("data class Mod(val folder", preview)
        self.assertNotIn("import com.sdvsync.mods.models.InstalledMod", preview)
        view = source("ui/components/LocalFolderAccessPanel.kt")
        self.assertIn("showModPreview", view)
        self.assertNotIn("ModManagerViewModel", view)
        manager = source("ui/viewmodels/ModManagerViewModel.kt")
        self.assertNotIn("CinderboxReadAccess", manager)
        self.assertIn("fileManager.listInstalledMods()", manager)
        self.assertIn("installedMods = emptyList()", manager)
        dst = source("local/CinderboxDownloadDestination.kt")
        self.assertIn("when (LocalFolderReadPolicy.state(selected))", dst)
        self.assertIn("StoragePreflight.requireWritable(selected)", dst)


if __name__ == "__main__":
    unittest.main()
