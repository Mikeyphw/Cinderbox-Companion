"""Mobile-console source and packaging contracts; managed fixtures execute in CI."""
import json
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
BRIDGE = ROOT / 'bridge/CinderboxConsoleBridge'


class MobileConsoleContract(unittest.TestCase):
    def test_optional_exact_runtime_and_cleanup(self):
        source = (BRIDGE / 'NativeMobileInput.cs').read_text()
        for token in ('Cinderbox.Game.Mobile.VirtualJoypad', 'Cinderbox.Game.Input.DirectTouchEvents',
                      'Microsoft.Xna.Framework.Input.KeyboardInput', 'typeof(Task<string>)',
                      'SetUIExclusionZone', 'RemoveUIExclusionZone', 'RemoveEventHandler',
                      'ToUi(x,y,scale)', 'events.Count < 64', 'ReferenceEquals(owner, keyboardOwner)'):
            self.assertIn(token, source)
        manifest = json.loads((BRIDGE / 'manifest.json').read_text())
        self.assertFalse(manifest.get('Dependencies'))
        self.assertNotIn('SoManyElements', (BRIDGE / 'CinderboxConsoleBridge.csproj').read_text())

    def test_game_thread_and_gesture(self):
        source = (BRIDGE / 'NativeConsoleRuntime.cs').read_text()
        for token in ('mobile.PollKeyboard(menu', 'model.ReplaceDraft(entered)', 'mobile.Drain()',
                      'mobile.MouseDuplicate', 'touch.Phase != NativeMobileInput.Phase.Ended',
                      'DragScroll(y)', 'mobile.InvalidateKeyboard()', 'mobile.ClearZone()', 'mobile.Dispose()'):
            self.assertIn(token, source)
        fixture = (ROOT / 'bridge/CinderboxConsoleBridge.Tests/NativeMobileFixtures.cs').read_text()
        self.assertIn('CB_SC10_HF01_SC13_MOBILE_FIXTURES_PASS', fixture)
        self.assertIn('NativeMobileFixtures.Run(check)', (ROOT / 'bridge/CinderboxConsoleBridge.Tests/NativeConsoleFixtures.cs').read_text())


if __name__ == '__main__':
    unittest.main()
