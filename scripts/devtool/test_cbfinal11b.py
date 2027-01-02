"""FINAL11B source contracts; actual Android behavior requires device qualification."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / "app/src/main/java/com/sdvsync"
ANDROID = "{http://schemas.android.com/apk/res/android}"
def read(path): return (MAIN / path).read_text()

class Final11B(unittest.TestCase):
    def test_protected_tile_and_private_trampoline(self):
        manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot()
        tile = next(x for x in manifest.findall("application/service") if x.attrib[ANDROID+"name"] == ".console.ConsoleTileService")
        self.assertEqual(tile.attrib[ANDROID+"permission"], "android.permission.BIND_QUICK_SETTINGS_TILE")
        activity = next(x for x in manifest.findall("application/activity") if x.attrib[ANDROID+"name"] == ".console.ConsoleShortcutActivity")
        self.assertEqual(activity.attrib[ANDROID+"exported"], "false")
        self.assertIn("unlockAndRun", read("console/ConsoleTileService.kt"))
        self.assertIn("startActivityAndCollapse(PendingIntent", read("console/ConsoleTileService.kt"))
        self.assertIn("onWindowFocusChanged", read("console/ConsoleShortcutActivity.kt"))

    def test_tile_legacy_lint_exception_is_api_bounded(self):
        tile = read("console/ConsoleTileService.kt")
        self.assertIn('if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent', tile)
        self.assertIn('else collapseLegacy(launch)', tile)
        self.assertIn('@SuppressLint("StartActivityAndCollapseDeprecated")', tile)
        legacy = tile.split('private fun collapseLegacy', 1)[1].split('companion object', 1)[0]
        self.assertIn('check(Build.VERSION.SDK_INT < 34)', legacy)
        self.assertEqual(tile.count('startActivityAndCollapse(launch)'), 1)

    def test_notification_session_and_shared_engine(self):
        service = read("console/ConsoleOverlayService.kt")
        self.assertIn("intent?.getStringExtra(SESSION) != session", service)
        self.assertIn("intent?.action != START", service)
        self.assertIn("PendingIntent.FLAG_IMMUTABLE", service)
        self.assertEqual(service.count("engine.acquire()"), 1)
        self.assertIn("ConsoleShortcutActivity.openConsoleIntent", service)

    def test_log_location_and_explicit_kind(self):
        files = read("console/ConsoleLogFiles.kt")
        access = read("console/ConsoleLogAccess.kt")
        self.assertIn('DESKTOP("Desktop ErrorLogs", "desktop/ErrorLogs")', files)
        self.assertIn('val names = listOf(CRASH, NAME)', files)
        self.assertIn('const val CRASH = "SMAPI-crash.txt"', files)
        self.assertIn('kind?.let { listOf(it.filename) } ?: names', files)
        self.assertIn('File(Location.DESKTOP.folder(), it)', files)
        self.assertIn("found[kind.filename]", access)
        self.assertIn("ConsoleLogFiles.discover(selection.kind)", access)
        self.assertNotIn("ConsoleLogFiles.priority(it.log)", access)

    def test_profile_activation_requires_dependency_compatibility(self):
        # CB-MOD27 supersedes FINAL11B's advisory-only activation policy.
        loadout = read("mods/AdvancedLoadoutPolicy.kt")
        self.assertIn("ModCompatibility.preview(mods, target)", loadout)
        self.assertNotIn("compatibilityAdvisory = true", loadout)
        self.assertIn("preview.blockers.isEmpty()", loadout)
        compat = read("mods/ModCompatibility.kt")
        self.assertIn("compatibilityAdvisory: Boolean = false", compat)
        self.assertIn("audit(mods, target)", compat)
        self.assertIn("nameIssues + pathIssues", compat)
        self.assertIn("fresh.preview == plan.preview", read("mods/ModFileManager.kt"))
        self.assertIn("draft.desired.profileId != selected.activeId && plan.membershipErrors.isNotEmpty()",
                      read("ui/viewmodels/ModManagerViewModel.kt"))
        self.assertIn("require(blockers.isEmpty())", read("rootprofiles/RootProfilePlan.kt"))

    def test_comment_normalization_at_parsers(self):
        self.assertIn("JsonText.comments(jsonString", read("mods/ModManifestParser.kt"))
        self.assertIn("JsonText.comments(text", read("mods/ModConflictScanner.kt"))
        self.assertIn("val normalized = JsonText.comments(text)", read("mods/profile/PortableProfileCodec.kt"))

if __name__ == "__main__": unittest.main()
