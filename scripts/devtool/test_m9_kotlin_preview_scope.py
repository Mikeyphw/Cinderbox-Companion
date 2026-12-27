"""Guard against Kotlin preview references to an out-of-scope M9 variable."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]

class M9PreviewKotlinSourceContract(unittest.TestCase):
    def test_preview_uses_declared_match_collection_not_removed_existing_variable(self):
        source = (ROOT / 'app/src/main/java/com/sdvsync/mods/ModFileManager.kt').read_text(encoding='utf-8')
        preview = source.split('            val changes = incomingManifests.map { (manifestFile, manifest) ->', 1)[1].split(
            '            return ModArchivePreview(digest, changes,', 1)[0]
        self.assertIn('val matches = currentMods.filter', preview)
        self.assertIn('require(matches.size <= 1)', preview)
        self.assertIn('check(!target.exists() || matches.isNotEmpty())', preview)
        self.assertNotIn('check(!target.exists() || existing != null)', preview)

    def test_health_is_a_separate_read_only_observation(self):
        source = (ROOT / 'app/src/main/java/com/sdvsync/mods/ModFileManager.kt').read_text()
        scan = source.split('fun scanHealth()', 1)[1].split('fun listRetainedSnapshots()', 1)[0]
        self.assertIn('ModHealth.scan(modsDir, parser::parse)', scan)
        self.assertNotIn('recover(', scan)
        health = (ROOT / 'app/src/main/java/com/sdvsync/mods/ModHealth.kt').read_text()
        for forbidden in ('Files.delete', 'Files.move', 'Files.copy', 'Files.write',
                          'renameTo(', 'deleteRecursively(', 'mkdirs(', 'recover('):
            self.assertNotIn(forbidden, health)
        for guard in ('NOFOLLOW_LINKS', 'MAX_ENTRIES', 'MAX_MANIFEST_BYTES', 'MAX_ISSUES', 'SCAN_LIMIT'):
            self.assertIn(guard, health)
        self.assertLess(source.index('val incomingManifests = manifests.map'),
                        source.index('val inventory = try { scanInventoryForReview(ids) }'))
        self.assertIn('currentReview.approvalKey == approvedReviewKey', source)

    def test_diagnostic_entry_points_are_available_without_inventory(self):
        screens = ROOT / 'app/src/main/java/com/sdvsync/ui/screens'
        screen = (screens / 'ModManagerScreen.kt').read_text()
        self.assertLess(screen.index('onHealth = { showHealth = true }'),
                        screen.index('state.error != null ->'))
        self.assertIn('onHealth = { healthTab = 0; healthOpen = true }', (screens / 'ModDownloadsScreen.kt').read_text())
        self.assertIn('cbmod08.review-health', (screens / 'ModArchiveReviewDialog.kt').read_text())
        self.assertIn('ActivityResultContracts.OpenDocument()', (screens / 'ModHealthDialog.kt').read_text())

    def test_dependency_queue_guards_exact_file_and_existing_install_review(self):
        mods = ROOT / 'app/src/main/java/com/sdvsync/mods'
        service = (mods / 'ModDownloadService.kt').read_text()
        self.assertIn('DependencyQueue(this).requiresReview(item.source, item.modId, item.fileId)', service)
        queue = (mods / 'DependencyQueue.kt').read_text()
        self.assertIn('withDependencyBinding { protected ->', queue)
        self.assertIn('prior.uniqueId == file.uniqueId', queue)
        self.assertIn('minimumVersions.all', queue)
        self.assertIn('prefs.edit().remove(ACTIVE)', queue)
        self.assertNotIn('prefs.edit().clear()', queue)
        vm = (ROOT / 'app/src/main/java/com/sdvsync/ui/viewmodels/ModManagerViewModel.kt').read_text()
        self.assertIn('verifyDependencyFile(reviewReceipt, prior)', vm)
        self.assertIn('verifyDependencyFile(receipt, preview)', vm)
        self.assertIn('fresh.entries == observed.entries', vm)
        self.assertIn('ModDependencyPlanner.isSatisfied(fresh', vm)
        self.assertIn('next == expected', vm)

if __name__ == '__main__': unittest.main()
