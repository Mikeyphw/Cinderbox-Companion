from pathlib import Path
import json
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / 'app/src/main/java/com/sdvsync/console'
BRIDGE = ROOT / 'bridge/CinderboxConsoleBridge'
ANDROID = '{http://schemas.android.com/apk/res/android}'

class BridgeContract(unittest.TestCase):
    def test_provider_caller_authentication_and_no_network_or_file_surface(self):
        manifest = ET.parse(ROOT / 'app/src/main/AndroidManifest.xml').getroot()
        provider = next(p for p in manifest.findall('application/provider') if p.get(ANDROID+'name') == '.console.ConsoleCommandProvider')
        self.assertEqual(provider.get(ANDROID+'authorities'), '${applicationId}.consolecommands')
        self.assertEqual(provider.get(ANDROID+'grantUriPermissions'), 'false')
        text = (MAIN / 'ConsoleCommandProvider.kt').read_text()
        for term in ('Binder.getCallingUid()', 'getPackagesForUid(uid)', 'callingPackage != "com.game.cinderbox"', 'BuildConfig.CBNX_LAB', 'raw.length <= 65_536'):
            self.assertIn(term, text)
        self.assertNotIn('openFile(', text)

    def test_native_raw_queue_not_callback_or_shell(self):
        source = (BRIDGE / 'ModEntry.cs').read_text()
        for term in ('RuntimeCompatibility.Probe', 'UpdateTicked += OnTick', 'enqueue(request.Command)', 'ack = "queued"', 'protected override void Dispose'):
            self.assertIn(term, source)
        runtime = (BRIDGE / 'RuntimeCompatibility.cs').read_text()
        for term in ('RawCommandQueue', 'CreateDelegate', 'StardewModdingAPI.Framework.CommandQueue'):
            self.assertIn(term, runtime)
        self.assertNotIn('Callback.Invoke', source + runtime)
        self.assertNotIn('Process.Start', source + runtime)
        self.assertIn('poll_v1', (BRIDGE / 'AndroidBinder.cs').read_text())
        manifest = json.loads((BRIDGE / 'manifest.json').read_text())
        self.assertEqual(manifest['EntryDll'], 'CinderboxConsoleBridge.dll')

    def test_ui_and_bundled_review(self):
        screen = (ROOT / 'app/src/main/java/com/sdvsync/ui/screens/SmapiConsoleScreen.kt').read_text()
        overlay = (MAIN / 'ConsoleOverlayService.kt').read_text()
        self.assertIn('consoleCommands.submit', screen)
        self.assertIn('consoleCommands.submit', overlay)
        self.assertIn('queue.enqueue(temp', screen)
        self.assertIn('FLAG_NOT_FOCUSABLE.inv()', overlay)
        workflow = (ROOT / '.github/workflows/build.yml').read_text()
        self.assertIn('package_console_bridge.py', workflow)
        self.assertIn('console-bridge.zip', workflow)

if __name__ == '__main__': unittest.main()
