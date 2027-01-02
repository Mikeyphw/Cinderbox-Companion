#!/usr/bin/env python3
"""Offline classification, cadence and security regression checks."""
from pathlib import Path
from unittest import TestCase, main, mock
import importlib.util
import subprocess
import tempfile

MODULE = Path(__file__).with_name('cinderbox_ci_policy.py')
spec = importlib.util.spec_from_file_location('cinderbox_ci_policy', MODULE)
policy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(policy)

class ClassificationTests(TestCase):
    def test_retired_isolated_lab_cannot_reenter_ci(self):
        root = MODULE.parents[2]
        for workflow in (root / ".github/workflows").glob("*.y*ml"):
            with self.subTest(workflow=workflow.name):
                self.assertNotRegex(workflow.name, r"(?i)cbnx.*lab")
                self.assertNotRegex(workflow.read_text(),
                    r"(?i)cbnxLab|cbnxDevice|cbnx06[_-](?:full[_-])?lab|cbnx[_-]device[_-]lab")
        gradle = (root / "app/build.gradle.kts").read_text()
        self.assertNotRegex(gradle, r"cbnxLab|cbnxDevice")
        self.assertIn('testBuildType = "debug"', gradle)
        for flag in ("CBNX_LAB", "CBNX_DEVICE_LAB"):
            self.assertIn(f'buildConfigField("boolean", "{flag}", "false")', gradle)
        self.assertFalse((root / "app/src/cbnxLab").exists())
        self.assertFalse((root / "scripts/devtool/test_cbnx_device_lab.py").exists())

    def test_targeted_android_runs_lint_before_merge(self):
        workflow = MODULE.parents[2] / ".github/workflows/cinderbox-targeted.yml"
        self.assertIn(":app:testDebugUnitTest :app:lintDebug :app:assembleDebug", workflow.read_text())

    def test_docs_never_compile_android(self):
        x = policy.classify(['docs/CBNX02B.md'])
        self.assertFalse(x['needs_android'])
        self.assertEqual(x['source_gates'], [])

    def test_download_queue_runs_source_guards_and_android(self):
        x = policy.classify(['app/src/main/java/com/sdvsync/mods/ModDownloadService.kt'])
        self.assertTrue(x['needs_android'])
        self.assertIn('cbnx02_source_gate.py', x['source_gates'])
        self.assertIn('cbnx01_gate.py', x['source_gates'])

    def test_nexus_viewmodel_and_bridge_are_safety_scoped(self):
        x = policy.classify(['app/src/main/java/com/sdvsync/mods/api/NexusBrowserHandoff.kt'])
        self.assertIn('nex_r5_gate.py', x['source_gates'])
        self.assertIn('cbnx01_gate.py', x['source_gates'])

    def test_saved_and_catalog_surface_edits_run_legacy_nexus_contracts(self):
        for path in (
            "app/src/main/java/com/sdvsync/ui/screens/ApprovedModsScreen.kt",
            "app/src/main/java/com/sdvsync/ui/screens/MyModsScreen.kt",
            "app/src/main/java/com/sdvsync/ui/viewmodels/ModBrowseViewModel.kt",
            "app/src/androidTest/java/com/sdvsync/ui/ux/NexR4OfflineSavedTest.kt",
            "scripts/devtool/nex_r4_gate.py",
        ):
            with self.subTest(path=path):
                x = policy.classify([path])
                for version in ("r1", "r4"):
                    self.assertIn(f"nex_{version}_gate.py", x["source_gates"])
                    self.assertIn(f"test_nex_{version}_gate.py", x["source_tests"])

    def test_installation_adapter_changes_run_workspace_contracts(self):
        for path in (
            'app/src/main/java/com/sdvsync/installation/GameInstallationAdapter.kt',
            'app/src/main/java/com/sdvsync/cinderbox/CinderboxInstallationAdapter.kt',
            'scripts/devtool/test_cbwork03_adapters.py',
        ):
            result = policy.classify([path])
            self.assertIn('test_cbwork02_lifecycle.py', result['source_tests'])
            self.assertIn('test_cbwork03_adapters.py', result['source_tests'])
            self.assertIn('test_cbwork04_local_workspace.py', result['source_tests'])
            self.assertIn('test_m9_kotlin_preview_scope.py', result['source_tests'])
            if path.startswith('app/'):
                self.assertTrue(result['needs_android'])

    def test_unknown_android_fails_closed_to_broad_contracts(self):
        x = policy.classify(['app/src/main/java/com/sdvsync/unknown/BrandNew.kt'])
        self.assertTrue(x['needs_android'])
        self.assertIn('nex_r5_gate.py', x['source_gates'])
        self.assertIn('r43c_gate.py', x['source_gates'])

    def test_legacy_full_build_contracts_run_on_relevant_prs(self):
        for path in (
            'app/src/main/java/com/sdvsync/installation/GameInstallationAdapter.kt',
            'app/src/main/java/com/sdvsync/cinderbox/CinderboxInstallationAdapter.kt',
            'app/src/main/java/com/sdvsync/ui/viewmodels/GameDownloadViewModel.kt',
            'app/src/main/java/com/sdvsync/ui/screens/GameDownloadScreen.kt',
            'scripts/devtool/m24_shared_depot_gate.py',
            'scripts/devtool/test_m24_shared_depot_gate.py',
        ):
            with self.subTest(path=path):
                x = policy.classify([path])
                self.assertIn('m24_shared_depot_gate.py', x['source_gates'])
                self.assertIn('test_m24_shared_depot_gate.py', x['source_tests'])
        for path in ('app/src/main/java/com/sdvsync/MainActivity.kt',
                     'app/src/main/java/com/sdvsync/ui/policy/WorkspaceNavigationPolicy.kt',
                     'scripts/devtool/earthy_ui_source.py', 'scripts/devtool/ui_d01_gate.py',
                     'scripts/devtool/test_ui_earthy.py'):
            with self.subTest(path=path):
                self.assertIn('test_ui_earthy.py', policy.classify([path])['source_tests'])
        self.assertIn('test_ui_earthy.py', policy.classify([
            'app/src/main/java/com/sdvsync/MainActivity.kt',
            'app/src/main/java/com/sdvsync/mods/ModFileManager.kt',
        ])['source_tests'])

    def test_game_deployment_changes_route_the_new_safety_suite(self):
        for path in (
            'app/src/main/java/com/sdvsync/fileaccess/PrivilegedGameDeploymentWorker.kt',
            'app/src/main/java/com/sdvsync/fileaccess/PrivilegedGameDeploymentBackend.kt',
            'app/src/main/java/com/sdvsync/download/GameDownloadRecovery.kt',
            'scripts/devtool/test_cbfinal07_game_deployment.py',
        ):
            result = policy.classify([path])
            self.assertIn('test_cbfinal07_game_deployment.py', result['source_tests'])
            self.assertIn('r43c_gate.py', result['source_gates'])

    def test_workflow_edit_runs_all_source_gates_but_not_android(self):
        x = policy.classify(['.github/workflows/build.yml'])
        self.assertTrue(x['ci_sensitive'])
        self.assertFalse(x['needs_android'])
        self.assertIn('cbnx02_source_gate.py', x['source_gates'])

    def test_workflow_and_integrity_pin_changes_run_full_contracts(self):
        for path in ('.github/workflows/build.yml', '.github/workflows/devtool-android-build.yml',
                     'scripts/devtool/ci_workflow_contract.py', 'scripts/devtool/test_a10_lane_consolidation.py',
                     'scripts/devtool/test_m3g_devtool_ci.py'):
            with self.subTest(path=path):
                plan = policy.classify([path])
                self.assertTrue(plan['ci_sensitive'])
                self.assertFalse(plan['needs_android'])
                for test in ('test_a10_lane_consolidation.py', 'test_m3g_devtool_ci.py'):
                    self.assertIn(test, plan['source_tests'])
                    self.assertIn(test, policy.ALLOWED_SOURCE_TESTS)

    def test_deleted_gate_is_not_silently_ignored(self):
        x = policy.classify(['scripts/ci/cinderbox_ci_policy.py'])
        self.assertIn('nex_r5_gate.py', x['source_gates'])

class SourceTestRunnerTests(TestCase):
    def setUp(self):
        self.t = tempfile.TemporaryDirectory(prefix='cbnx-ci-source-tests-')
        self.addCleanup(self.t.cleanup)
        self.root = Path(self.t.name)
        (self.root / 'scripts/devtool').mkdir(parents=True)

    def source(self, filename, code):
        path = self.root / 'scripts/devtool' / filename
        path.write_text(code, encoding='utf-8')
        return path

    def test_nxm_standalone_assertions_are_executed_not_skipped(self):
        name = 'test_cbnx01_nxm_ingress.py'
        self.source(name, 'from pathlib import Path\nPath("witness.txt").write_text("executed")\n')
        policy.run_source_test(name, self.root)
        self.assertEqual((self.root / 'witness.txt').read_text(), 'executed')

    def test_nxm_standalone_failure_blocks_qualification(self):
        name = 'test_cbnx01_nxm_ingress.py'
        self.source(name, 'raise AssertionError("credential exposed")\n')
        with self.assertRaises(subprocess.CalledProcessError):
            policy.run_source_test(name, self.root)

    def test_class_based_regression_is_discovered_and_executed(self):
        name = 'test_ux08a_gate.py'
        self.source(name, 'import unittest\nclass T(unittest.TestCase):\n'
                          '    def test_real(self):\n'
                          '        __import__("pathlib").Path("witness.txt").write_text("unit")\n')
        policy.run_source_test(name, self.root)
        self.assertEqual((self.root / 'witness.txt').read_text(), 'unit')

    def test_empty_unittest_suite_fails_instead_of_silent_pass(self):
        name = 'test_ux08a_gate.py'
        self.source(name, 'print("zero tests")\n')
        with self.assertRaises(subprocess.CalledProcessError):
            policy.run_source_test(name, self.root)

    def test_missing_linked_and_unlisted_tests_refused(self):
        name = 'test_ux08a_gate.py'
        with self.assertRaisesRegex(RuntimeError, 'MISSING_SOURCE_TEST'):
            policy.run_source_test(name, self.root)
        self.source(name, 'import unittest\n')
        (self.root / 'scripts/devtool' / name).unlink()
        (self.root / 'scripts/devtool' / name).symlink_to(self.root / 'witness.txt')
        with self.assertRaisesRegex(RuntimeError, 'MISSING_SOURCE_TEST'):
            policy.run_source_test(name, self.root)
        with self.assertRaisesRegex(RuntimeError, 'SOURCE_TEST_UNLISTED'):
            policy.run_source_test('untrusted.py', self.root)

class GateTests(TestCase):
    def setUp(self):
        self.t = tempfile.TemporaryDirectory(prefix='cbnx-ci-unit-')
        self.addCleanup(self.t.cleanup)
        self.root = Path(self.t.name)
        self.git('init', '-q', '-b', 'master')
        self.git('config', 'user.name', 'Test Only')
        self.git('config', 'user.email', 'test@example.invalid')
        self.commit('README.md', 'baseline')
        self.base = self.git('rev-parse', 'HEAD')
        self.p = mock.patch.object(policy, 'INITIAL_BASELINE', self.base)
        self.p.start()
        self.addCleanup(self.p.stop)

    def git(self, *args):
        return subprocess.check_output(['git', *args], cwd=self.root, text=True).strip()

    def commit(self, path, contents):
        f = self.root / path
        f.parent.mkdir(parents=True, exist_ok=True)
        f.write_text(contents, encoding='utf-8')
        self.git('add', '--', path)
        self.git('commit', '-q', '-m', 'synthetic overlay')

    def plan(self, **kw):
        return policy.gate_plan(self.git('rev-parse', 'HEAD'), cwd=self.root, **kw)

    def test_not_due_before_fifth_mainline_commit(self):
        for n in range(4):
            self.commit(f'docs/{n}.txt', str(n))
        self.assertFalse(self.plan()['due'])
        self.assertEqual(self.plan()['first_parent_units'], 4)
        self.commit('docs/fifth.txt', '5')
        self.assertTrue(self.plan()['due'])
        self.assertIn('cadence', self.plan()['reasons'])

    def test_ordinary_service_change_not_emergency_gate(self):
        self.commit('app/src/main/java/com/sdvsync/mods/ModDownloadService.kt', 'safe code')
        self.assertFalse(self.plan()['due'])

    def test_release_policy_change_immediate_full_gate(self):
        self.commit('docs/security/M3_RELEASE_POLICY.json', '{}')
        self.assertIn('security-sensitive', self.plan()['reasons'])

    def test_successful_gate_tag_resets_counter(self):
        self.commit('docs/a.txt', 'a')
        head = self.git('rev-parse', 'HEAD')
        self.git('tag', 'cinderbox-full-gate/123', head)
        self.assertEqual(self.plan()['first_parent_units'], 0)
        self.commit('docs/b.txt', 'b')
        self.assertEqual(self.plan()['first_parent_units'], 1)

    def test_non_mainline_tag_does_not_reset_counter(self):
        self.git('checkout', '-q', '-b', 'other')
        self.commit('docs/side.txt', 'side')
        self.git('tag', 'cinderbox-full-gate/rogue')
        self.git('checkout', '-q', 'master')
        self.commit('docs/main.txt', 'main')
        self.assertEqual(self.plan()['first_parent_units'], 1)

    def test_manual_forces_gate(self):
        self.assertTrue(self.plan(force=True)['due'])

    def test_invalid_cadence_refused(self):
        for n in (0, 26, -1):
            with self.assertRaises(ValueError):
                self.plan(interval=n)

    def test_wrong_baseline_refused(self):
        with mock.patch.object(policy, 'INITIAL_BASELINE', 'f' * 40):
            with self.assertRaises(RuntimeError):
                self.plan()

    def test_expected_jobs_are_nonempty_and_explicit(self):
        self.assertEqual(len(policy.REQUIRED), 6)
        self.assertTrue(all(policy.REQUIRED.values()))

if __name__ == '__main__':
    main(verbosity=2)
