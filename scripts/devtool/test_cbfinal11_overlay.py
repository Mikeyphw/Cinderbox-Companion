"""Native overlay integration contracts; actual window/input qualification is on-device."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / "app/src/main/java/com/sdvsync"
ANDROID = "{http://schemas.android.com/apk/res/android}"
def read(p): return (MAIN / p).read_text()

class OverlayContracts(unittest.TestCase):
    def test_manifest_private_foreground_service(self):
        manifest = ET.parse(ROOT / "app/src/main/AndroidManifest.xml").getroot()
        self.assertIn("android.permission.SYSTEM_ALERT_WINDOW",
                      {x.attrib[ANDROID+"name"] for x in manifest.findall("uses-permission")})
        services = manifest.findall("application/service")
        service = next(x for x in services if x.attrib[ANDROID+"name"] == ".console.ConsoleOverlayService")
        self.assertEqual(service.attrib[ANDROID+"exported"], "false")
        self.assertEqual(service.attrib[ANDROID+"foregroundServiceType"], "specialUse")
        self.assertEqual(service.attrib[ANDROID+"stopWithTask"], "false")

    def test_explicit_start_and_cleanup(self):
        service = read("console/ConsoleOverlayService.kt")
        screen = read("ui/screens/SmapiConsoleScreen.kt")
        self.assertIn("Settings.ACTION_MANAGE_OVERLAY_PERMISSION", screen)
        self.assertIn("if (!BuildConfig.CBNX_LAB)", screen)
        self.assertIn("BuildConfig.CBNX_LAB || !Settings.canDrawOverlays", service)
        self.assertIn("startForeground(NOTIFICATION", service)
        self.assertIn("START_NOT_STICKY", service)
        self.assertIn("Intent.ACTION_SCREEN_OFF", service)
        self.assertIn("wm.removeViewImmediate", service)
        self.assertIn("scope.cancel()", service)
        self.assertIn("lease?.close()", service)
        self.assertIn("Close overlay", service)

    def test_shared_reader_and_window_input_safety(self):
        service = read("console/ConsoleOverlayService.kt")
        self.assertIn("private val engine: LiveConsoleEngine by inject()", service)
        self.assertEqual(service.count("engine.acquire()"), 1)
        self.assertNotIn("LiveConsoleEngine(", service)
        self.assertNotIn("ConsoleLogAccess(", service)
        self.assertIn("FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL", service)
        self.assertIn("TYPE_APPLICATION_OVERLAY", service)
        self.assertNotIn("FLAG_NOT_TOUCHABLE", service)
        self.assertIn("setMinimized(minimized)", service)
        self.assertIn("onDisplayChanged", service)

    def test_controls_and_preferences(self):
        view = read("console/ConsoleOverlayView.kt")
        service = read("console/ConsoleOverlayService.kt")
        for label in ("Restore floating console", "Minimize console", "Close console",
                      "Drag to resize console", "Console background opacity", "Pause live console", "Follow latest log"):
            self.assertIn(label, view)
        self.assertIn("coerceIn(35, 100)", view)
        self.assertIn("MotionEvent.ACTION_MOVE", view)
        self.assertIn("tooltipText = title", view)
        self.assertIn('putInt("opacity"', service)
        self.assertIn('putInt("width"', service)
        self.assertIn('preferred.fit(w, h', service)

if __name__ == "__main__": unittest.main()
