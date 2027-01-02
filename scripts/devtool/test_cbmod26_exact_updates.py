"""Source integration gates for CB-MOD26 (behavior covered by JVM/device fixtures)."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"

def read(path):
    return (ROOT / path).read_text()

class ExactBulkUpdates(unittest.TestCase):
    def test_completion_requires_commit_receipt_not_version_presence(self):
        store = read("mods/AdvancedUpdateStore.kt")
        self.assertIn('AdvancedUpdatePolicy.targetPresent(mods, file)', store)
        self.assertIn('prefs.getString(RECEIPT + file.exactKey, null) ?: return@synchronized false', store)
        self.assertIn('record.getString("scope") == storageBinding', store)
        self.assertIn('action().also { if (it is InstallResult.Success) recordCommitted', store)
        self.assertIn('updates.recordCommitted(source, modId, fileId, preview, installed)', read("mods/ModFileManager.kt"))

    def test_dispatch_checks_entire_queue_before_network(self):
        dispatch = read("mods/BulkUpdateDispatch.kt")
        self.assertLess(dispatch.index("store.validateDispatch"), dispatch.index("nexus.getDownloadUrl"))
        self.assertIn("Result(count, existing, remaining.size - count - existing, stopped)", dispatch)
        self.assertIn("reserved >= 24", dispatch)

    def test_nested_disabled_destinations_and_other_exact_file_guards(self):
        policy = read("mods/AdvancedUpdatePolicy.kt")
        store = read("mods/AdvancedUpdateStore.kt")
        self.assertIn('normalized.removeSuffix(".disabled")', policy)
        self.assertIn("change.folder == installed[id]?.singleOrNull()?.folderName", store)
        self.assertIn("id !in otherSelected", policy)
        self.assertIn("ModCompatibility.audit(mods)", policy)
        self.assertIn("checkScope(bound, preview.storageBinding", store)
