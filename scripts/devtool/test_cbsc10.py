"""Native title and in-game console source contracts."""
import json
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
BRIDGE = ROOT / "bridge/CinderboxConsoleBridge"


class NativeConsoleContracts(unittest.TestCase):
    def test_native_menu_and_input(self):
        source = (BRIDGE / "NativeConsoleRuntime.cs").read_text()
        factory = (BRIDGE / "NativeMenuFactory.cs").read_text()
        for term in ['RenderedActiveMenu += RenderButton', 'ButtonPressed += Input', 'TitleReady', 'subMenu',
                     'Context.ScreenId', 'SButton.F8', 'SButton.RightStick', 'Suppress(e.Button)',
                     'ReferenceEquals(Active, parent)', 'ReferenceEquals(Sub, menu)', 'NativeMenuFactory.Build',
                     'receiveLeftClick', 'receiveGamePadButton', 'receiveScrollWheelAction']:
            self.assertIn(term, source)
        self.assertIn('DefineMethodOverride', factory)
        self.assertIn('AssemblyBuilderAccess.Run', factory)
        self.assertNotIn('Harmony', factory)

    def test_native_execution_and_log_bound(self):
        runtime = (BRIDGE / "NativeConsoleRuntime.cs").read_text()
        model = (BRIDGE / "NativeConsoleModel.cs").read_text()
        execution = (BRIDGE / "CommandExecution.cs").read_text()
        self.assertIn('"console", command, model.Add, Local', runtime)
        self.assertIn('ReferenceEquals(owned, menu) && OwnsMenu()', runtime)
        self.assertIn('__state.Source == "console"', execution)
        self.assertIn('Task.Run(() => NativeConsoleLog.Read(logPath))', runtime)
        self.assertIn('showLog && scroll == 0 && readTask == null', runtime)
        self.assertIn('64 * 1024', model)
        self.assertIn('TakeLast(200)', model)
        self.assertIn('GetField("LogManager", All)', model)
        self.assertIn('FileAccess.Read', model)
        self.assertNotIn('File.Write', model)

    def test_bundle_does_not_ship_game_assemblies(self):
        manifest = json.loads((BRIDGE / "manifest.json").read_text())
        self.assertEqual(manifest["Version"], "1.4.2")
        self.assertEqual(manifest["UniqueID"], "Mikeyphw.CinderboxConsoleBridge")
        packager = (ROOT / "scripts/bridge/package_console_bridge.py").read_text()
        self.assertIn("for path in (PROJECT / 'manifest.json', dll)", packager)
        tests = (ROOT / "bridge/CinderboxConsoleBridge.Tests/NativeConsoleFixtures.cs").read_text()
        self.assertIn('CB_SC10_NATIVE_CONSOLE_FIXTURES_PASS', tests)


if __name__ == "__main__":
    unittest.main()
