"""FINAL09 source regressions; Android UI and provider execution require hosted or device tests."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def read(path): return (ROOT / path).read_text()

class Final09Contracts(unittest.TestCase):
    def test_compact_catalog_and_offline_safety(self):
        screen = read("ui/screens/ApprovedModsScreen.kt")
        card = screen.split("private fun RemoteModCard", 1)[1].split("@Composable\n", 1)[0]
        self.assertNotIn("Surface(", card)
        self.assertNotIn("border(", card)
        self.assertIn("Modifier.size(68.dp)", card)
        self.assertIn("!offlineMetadataOnly && !mod.pictureUrl.isNullOrBlank()", card)
        self.assertIn("draftLocalFilter = it", screen)
        self.assertIn("filter = draftLocalFilter", screen)
        self.assertIn("toggleSavedCard", read("ui/screens/ApprovedModDetailScreen.kt"))

    def test_exact_file_and_journal_projection(self):
        vm = read("ui/viewmodels/ModDetailViewModel.kt")
        self.assertIn("mod.modId == modId && mod.sourceId == source", vm)
        self.assertIn("NexusDownloadPresentation.exactFile", vm)
        self.assertIn("downloadLinkRequest.compareAndSet(false, true)", vm)
        self.assertIn("ModDownloadJournal.revision.collect", vm)
        self.assertNotIn("downloadManager.progress", vm)
        policy = read("mods/NexusDownloadPresentation.kt")
        self.assertIn("files.singleOrNull", policy)
        self.assertIn("it.source == source && it.modId == modId", policy)
        self.assertIn("it.fileId == fileId", policy)
        detail = read("ui/screens/ApprovedModDetailScreen.kt")
        self.assertIn('items(group.files, key = { "file:', detail)

    def test_download_admission_uses_existing_provider_before_journal(self):
        manager = read("mods/ModDownloadManager.kt")
        service = read("mods/ModDownloadService.kt")
        self.assertLess(manager.index("requireDownloadStorage()"), manager.index("journal.admit("))
        self.assertIn("StoragePreflight.requireWritable(context.cacheDir)", manager)
        self.assertLess(service.index("fileManager.requireDownloadStorage()"), service.index('autoPreview?.storageProvider != "DIRECT"'))
        fm = read("mods/ModFileManager.kt")
        archive = fm.split("private fun archiveBackend", 1)[1].split("private fun recoverArchiveBatch", 1)[0]
        self.assertIn("privilegedOrganizationAllowed()", archive)
        self.assertIn('setOf("ROOT", "SHIZUKU")', archive)
        self.assertIn("it.reviewIdentity()", archive)
        self.assertIn('backend.id == "DIRECT"', archive)
        self.assertIn("StoragePreflight.requireWritable(modsDir)", archive)
        self.assertNotIn(".recover()", archive)

    def test_queue_exact_navigation_and_no_global_progress(self):
        screen = read("ui/screens/ModDownloadsScreen.kt")
        self.assertIn("items(visible, key = { it.id })", screen)
        self.assertIn("onOpenExactFile(record.modId, exact)", screen)
        self.assertNotIn("manager.progress.collect", screen)
        self.assertIn("while (showLegacy && toolsOpen)", screen)
        self.assertIn("onOpenExactFile = { modId, fileId ->", read("MainActivity.kt"))

if __name__ == "__main__": unittest.main()
