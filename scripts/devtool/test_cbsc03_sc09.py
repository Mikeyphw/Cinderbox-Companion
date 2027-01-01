"""Source-level invariants; managed fixtures exercise the actual Harmony hooks."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
BRIDGE = ROOT / "bridge/CinderboxConsoleBridge"
CONSOLE = ROOT / "app/src/main/java/com/sdvsync/console"


class NativeChatContract(unittest.TestCase):
    def test_local_only_native_path(self):
        chat = (BRIDGE / "ChatRuntime.cs").read_text()
        execution = (BRIDGE / "CommandExecution.cs").read_text()
        self.assertIn('GetMethod("runCommand"', chat)
        self.assertIn('GetMethod("addInfoMessage"', chat)
        self.assertNotIn('GetMethod("receiveChatMessage"', chat)
        self.assertIn('Context.ScreenId != 0', chat)
        self.assertIn('ReferenceEquals(self.currentChat!(), __instance)', chat)
        self.assertIn('StillLocal', execution)
        self.assertIn('GetMethod("TryParse"', execution)
        self.assertIn('enqueue(ticket)', execution)
        self.assertIn('ParsePostfix(ref object? __3, ref int __4', execution)
        self.assertNotIn('object?[] __args', execution)
        self.assertIn('!self.waiting.Remove(__0, out var request)', execution)
        self.assertIn('__0 = request.Raw;', execution)
        self.assertIn('Interlocked.CompareExchange', execution)
        self.assertIn('catch { result = "callback_failed"; throw; }', execution)
        self.assertIn('[ThreadStatic]', execution)
        self.assertIn('request.Output.Count >= 6', execution)

    def test_wire_is_additive_and_correlated(self):
        bridge = (BRIDGE / "ModEntry.cs").read_text()
        broker = (CONSOLE / "ConsoleCommandBroker.kt").read_text()
        self.assertIn('CB_CONSOLE_COMMAND id={id} source={source} outcome={outcome}', bridge)
        self.assertIn('resultId = sentReceipt?.id', bridge)
        self.assertIn('resultId == trackedId && pending == null', broker)
        self.assertIn('receipt', (ROOT / 'docs/roadmap/CB-SC03-SC09.md').read_text())
        self.assertIn('lastCatalogSent = 0', bridge)

    def test_packaging_and_fixtures(self):
        package = (ROOT / "scripts/bridge/package_console_bridge.py").read_text()
        self.assertIn('"0Harmony.dll"', package)
        self.assertIn('for path in (PROJECT / \'manifest.json\', dll)', package)
        workflow = (ROOT / ".github/workflows/cb-sc03-sc09.yml").read_text()
        self.assertIn('4.5.2.5', workflow)
        self.assertIn('package_console_bridge.py', workflow)
        self.assertIn('cinderbox-console-bridge-1.4.0', workflow)


if __name__ == "__main__":
    unittest.main()
