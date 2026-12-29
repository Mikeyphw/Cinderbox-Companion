"""Responsive shell, explicit preview preparation and source-pinned hosted qualification."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
APP = ROOT / "app/src/main/java/com/sdvsync"

class WorkspaceHardening(unittest.TestCase):
    def read(self, path):
        return (APP / path).read_text()

    def test_layout_uses_width_and_font_scale(self):
        chrome = self.read("ui/components/WorkspaceChrome.kt")
        for marker in ("BoxWithConstraints", "PrimaryNavigationPolicy.columns(maxWidth.value)",
                       "PrimaryDestination.entries.chunked(columns)", "heightIn(min = 52.dp)", "Role.Tab"):
            self.assertIn(marker, chrome)
        self.assertNotIn("maxLines = 2", chrome)
        for name in ("ModArchiveReviewDialog", "OperationCenterScreen"):
            source = self.read(f"ui/screens/{name}.kt")
            self.assertIn("WorkspaceLayoutPolicy.stackActions(", source)
            self.assertIn("Modifier.fillMaxWidth()", source)

    def test_global_siblings_and_cold_parent_request(self):
        main = self.read("MainActivity.kt")
        self.assertIn('previousBackStackEntry?.destination?.route == route && popBackStack()', main)
        self.assertIn('require(route == "download_queue" || route == "operation_center")', main)
        self.assertIn('if (mainCurrentRoute == null || mainEntry == null) return@LaunchedEffect', main)
        self.assertLess(main.index("if (switchToTab != null)"), main.index("else if (!startupApplied)"))
        self.assertNotIn("BOTTOM_BAR_ROUTES", main)
        self.assertIn('startDestination = startupRoute', main)

    def test_queue_entry_does_not_prepare_archive_or_scan_dependencies(self):
        queue = self.read("ui/screens/ModDownloadsScreen.kt")
        self.assertNotIn("autoRequestedHead", queue)
        self.assertNotIn("refreshSafetyState()", queue.split("val showReview =", 1)[0])
        self.assertIn("reviewModel.refreshSafetyState()", queue.split("val showReview =", 1)[1])
        health = self.read("ui/screens/ModHealthDialog.kt")
        self.assertIn("if (!embedded && initialTab == 0)", health)
        dep = self.read("ui/screens/ModDependencyPanel.kt")
        before = dep.split("if (report == null)", 1)[1].split("return", 1)[0]
        self.assertIn("DependencyQueue(context).active()", before)
        self.assertIn("Dispatchers.IO", before)
        self.assertNotIn("scanModHealth()", before)

    def test_workspace_restore_never_restores_root_or_global_overlay(self):
        main = self.read("MainActivity.kt")
        nav = main.split("val navigateToPrimaryTab:", 1)[1].split("val parentEntry", 1)[0]
        self.assertIn("setOf(WorkspaceNavigationPolicy.OVERVIEW, WorkspaceNavigationPolicy.SETTINGS)", nav)
        self.assertLess(nav.index("mainNavController.popBackStack()"),
                        nav.index("mainNavController.navigate(route)"))
        self.assertIn("targetPrimary != null && route == startupRoute", nav)
        self.assertIn("mainNavController.popBackStack(startupRoute, inclusive = false, saveState = true)", nav)
        self.assertLess(nav.index("route == startupRoute"), nav.index("restoreState = true"))
        self.assertIn("popUpTo(mainNavController.graph.findStartDestination().id) { saveState = true }", nav)

    def test_explicit_route_is_not_replaced_by_saved_stack_alias(self):
        main = self.read("MainActivity.kt")
        nav = main.split("val navigateToPrimaryTab:", 1)[1].split("val parentEntry", 1)[0]
        self.assertIn("targetPrimary != null && mainNavController.currentDestination?.route != route", nav)
        self.assertIn("mainNavController.popBackStack(route, inclusive = false, saveState = false)", nav)
        self.assertLess(nav.index("restoreState = true"), nav.index("restoreState = false"))
        self.assertIn('testTag("cbfinal.route.${currentRoute.orEmpty()}")', self.read("ui/components/WorkspaceChrome.kt"))
        device = (ROOT / "app/src/androidTest/java/com/sdvsync/qualification/R48RealActivityDeviceTest.kt").read_text()
        self.assertIn("awaitRoute(destination.route)", device)
        self.assertIn("awaitRoute(tab.route)", device)

    def test_native_workplaces_do_not_duplicate_global_queue_observation(self):
        for name in ("MyModsScreen", "ApprovedModsScreen"):
            ui = self.read(f"ui/screens/{name}.kt")
            self.assertIn("if (workspaceTab == null) item { ModQueueActivity(onOpenQueue) }", ui)
        self.assertNotIn("ModQueueActivity(", self.read("ui/screens/WorkspaceToolsScreen.kt"))

    def test_visual_lane_exact_head_and_unchanged_roster(self):
        workflow = (ROOT / ".github/workflows/r48-real-activity-acceptance.yml").read_text()
        self.assertIn("pull_request:", workflow)
        self.assertIn("R48_EXPECTED_SOURCE: ${{ github.event.pull_request.head.sha || github.sha }}", workflow)
        self.assertEqual(workflow.count("ReactiveCircus/android-emulator-runner@"), 1)
        self.assertIn('export GITHUB_SHA="${R48_EXPECTED_SOURCE:-${GITHUB_SHA:-}}"', workflow)
        self.assertIn('r48_verify.py', workflow)
        device = (ROOT / "app/src/androidTest/java/com/sdvsync/qualification/R48RealActivityDeviceTest.kt").read_text()
        self.assertEqual(device.count("@Test fun "), 4)
        self.assertIn("assertFivePrimaryTabs()", device)
        self.assertIn("cbwork07.global.activity", device)
        self.assertIn('PrimaryDestination.entries.forEach { primary(it).assertIsDisplayed() }', device)

if __name__ == "__main__":
    unittest.main()
