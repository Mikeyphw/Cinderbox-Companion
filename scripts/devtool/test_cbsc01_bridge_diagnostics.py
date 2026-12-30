"""SC01 contracts: additive diagnostics, fail-closed queue and independent catalog."""
import json
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
BRIDGE = ROOT / "bridge/CinderboxConsoleBridge"
CONSOLE = ROOT / "app/src/main/java/com/sdvsync/console"


class BridgeDiagnosticsContract(unittest.TestCase):
    def test_version_and_wire_codes_agree(self):
        manifest = json.loads((BRIDGE / "manifest.json").read_text())
        mod = (BRIDGE / "ModEntry.cs").read_text()
        runtime = (BRIDGE / "RuntimeCompatibility.cs").read_text()
        diagnostics = (CONSOLE / "BridgeDiagnostics.kt").read_text()
        version = manifest["Version"]
        self.assertIn(f'BridgeVersion = "{version}"', mod)
        self.assertIn(f'BUNDLED_VERSION = "{version}"', diagnostics)
        for code in ("core_missing", "singleton_unavailable", "queue_missing",
                     "queue_signature_mismatch", "queue_probe_failed", "tick_hook_failed", "ready"):
            self.assertIn(f'"{code}"', mod + runtime)
            self.assertIn(f'"{code}"', diagnostics)
        self.assertIn("version = 1, session", mod)
        self.assertIn('bridge = new { version = BridgeVersion', mod)

    def test_incompatibility_reported_without_command_queue_and_catalog_optional(self):
        mod = (BRIDGE / "ModEntry.cs").read_text()
        runtime = (BRIDGE / "RuntimeCompatibility.cs").read_text()
        broker = (CONSOLE / "ConsoleCommandBroker.kt").read_text()
        provider = (CONSOLE / "ConsoleCommandProvider.kt").read_text()
        self.assertIn('_ = Task.Run(PollLoop);', mod)
        self.assertLess(mod.index('Monitor.Log($"CB_CONSOLE_BRIDGE version='), mod.index('_ = Task.Run(PollLoop);'))
        self.assertIn('ready = enqueue != null', mod)
        self.assertIn('if (getAll != null &&', mod)
        self.assertIn('catch { manager = null; getAll = null; }', runtime)
        self.assertIn('ready && diagnostics?.allowsCommands != false', broker)
        self.assertIn('if (!canDeliver || delivered) return null', broker)
        self.assertIn('if (request.has("bridge"))', provider)
        self.assertIn('diagnostics?.copy(catalog = BridgeCatalogStatus.UNAVAILABLE)', provider)
        self.assertIn('Binder.getCallingUid()', provider)
        self.assertIn('callingPackage != "com.game.cinderbox"', provider)

    def test_transport_and_privacy_contracts(self):
        binder = (BRIDGE / "AndroidBinder.cs").read_text()
        mod = (BRIDGE / "ModEntry.cs").read_text()
        self.assertIn("var a = access ??= new Access();", binder)
        self.assertNotIn("Lazy<Access>", binder)
        self.assertIn("TargetInvocationException", binder)
        self.assertIn("provider_unavailable_or_rejected", binder)
        self.assertIn("binder_access_denied", binder)
        self.assertIn("if (transportStatus == code) return", mod)
        self.assertNotIn("+ request.Command", mod)
        self.assertNotIn("error.Message", mod)
        self.assertIn("CB_CONSOLE_BRIDGE transport={code}", mod)
        package = (ROOT / "scripts/bridge/package_console_bridge.py").read_text()
        self.assertIn("CinderboxConsoleBridge.Tests/CinderboxConsoleBridge.Tests.csproj", package)
        self.assertIn("for path in (PROJECT / 'manifest.json', dll)", package)

    def test_console_changes_trigger_canonical_qualification(self):
        workflow = (ROOT / ".github/workflows/cbnx-device-lab.yml").read_text()
        for path in ("bridge/CinderboxConsoleBridge/**", "bridge/CinderboxConsoleBridge.Tests/**",
                     "app/src/main/java/com/sdvsync/console/**", "scripts/bridge/package_console_bridge.py",
                     "scripts/devtool/test_cbsc01_bridge_diagnostics.py"):
            self.assertIn(f"- '{path}'", workflow)
        self.assertIn("uses: ./.github/workflows/build.yml", workflow)
        self.assertIn("-p 'test_cbsc01_bridge_diagnostics.py'", workflow)


if __name__ == "__main__":
    unittest.main()
