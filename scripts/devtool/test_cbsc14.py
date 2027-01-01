"""Mobile bridge contract checks; managed behavior is exercised in the CI fixture."""
from pathlib import Path
import unittest
import hashlib
import struct

ROOT = Path(__file__).resolve().parents[2]
BRIDGE = ROOT / "bridge/CinderboxConsoleBridge"


class MobileConsoleContracts(unittest.TestCase):
    def test_optional_mobile_abi_and_cleanup(self):
        source = (BRIDGE / "NativeMobileInput.cs").read_text()
        for term in ("KeyboardInput", "Task<string>", "DirectTouchEvents", 'Add("Began"', 'Add("Held"', 'Add("Ended"',
                     "RemoveUIExclusionZone", "RemoveSimplePreInputHandler", "RemoveEventHandler", "RawRect"):
            self.assertIn(term, source)
        self.assertIn("addPre != null && removePre != null", source)
        self.assertNotIn("SoManyElements", source)

    def test_embedded_entry_art(self):
        data = (BRIDGE / "Assets/keybindings-button.png").read_bytes()
        self.assertEqual(data[:8], b"\x89PNG\r\n\x1a\n")
        self.assertEqual(struct.unpack(">II", data[16:24]), (162, 75))
        self.assertEqual(hashlib.sha256(data).hexdigest(),
                         "b350bc23a7b4ab20512629eb8b6cee895db236ec7c9368e5e9c5e8463693c84d")
        project = (BRIDGE / "CinderboxConsoleBridge.csproj").read_text()
        self.assertIn('EmbeddedResource Include="Assets/keybindings-button.png"', project)
        runtime = (BRIDGE / "NativeConsoleRuntime.cs").read_text()
        for term in ("gfx.DrawEntry(batch, box, pressed)", "gfx.DrawCursor(owner, batch)", "CompleteMouseEntry", "DrawEntryTooltip"):
            self.assertIn(term, runtime)

    def test_menu_results_and_touch(self):
        source = (BRIDGE / "NativeConsoleRuntime.cs").read_text()
        for term in ("PollKeyboard()", "ReferenceEquals(owner, menu)", "ResetTouch()", "mobile.ClearZone()",
                     "mobile.Dispose()", "QueueMouse", "FlushMouse", "touching && IsOpen", "TouchHeld", "touchRemainder",
                     "model.TryReplace(value)", "showSuggestions"):
            self.assertIn(term, source)
        fixtures = (ROOT / "bridge/CinderboxConsoleBridge.Tests/NativeMobileFixtures.cs").read_text()
        self.assertIn("CB_SC14_MOBILE_CONSOLE_FIXTURES_PASS", fixtures)


if __name__ == "__main__":
    unittest.main()
