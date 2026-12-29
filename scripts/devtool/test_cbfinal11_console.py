"""Shared live console contracts. Android transport and visual qualification remain separate."""
from pathlib import Path
import unittest
ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / "app/src/main/java/com/sdvsync"
def read(p): return (MAIN / p).read_text()
class ConsoleContracts(unittest.TestCase):
    def test_shared_engine_surface_leases_and_single_poll_loop(self):
        engine = read("console/LiveConsoleEngine.kt")
        screen = read("ui/screens/SmapiConsoleScreen.kt")
        self.assertIn("single { com.sdvsync.console.LiveConsoleEngine(androidContext()) }",read("di/AppModule.kt"))
        self.assertIn("engine.acquire()", screen)
        self.assertIn("finally { lease.close() }", screen)
        self.assertIn("repeatOnLifecycle(Lifecycle.State.STARTED)", screen)
        self.assertIn("consumers.map { it > 0 }.distinctUntilChanged()", engine)
        self.assertIn("if (!config.active || config.paused)", engine)
        self.assertNotIn("openFileDescriptor", screen)
    def test_fixed_narrow_read_protocol_and_lab_deny(self):
        files = read("console/ConsoleLogFiles.kt")
        access = read("console/ConsoleLogAccess.kt")
        aidl = (ROOT / "app/src/main/aidl/com/sdvsync/fileaccess/IFileService.aidl").read_text()
        self.assertIn("byte[] readSmapiConsoleWindow() = 16;", aidl)
        self.assertIn("require(!BuildConfig.CBNX_LAB)", files)
        self.assertIn("OsConstants.O_NOFOLLOW", files)
        self.assertIn("Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS)", files)
        self.assertIn("require(data.size in 5..MAX_RESPONSE)", files)
        self.assertIn("detector.isRootExplicitlyEnabled()", access)
        self.assertIn("ShizukuFileAccess.isAvailable()", access)
        self.assertNotIn("requestPermission(", access)
        self.assertNotIn("writeFileChunk(", access)
        self.assertIn("Location.entries.singleOrNull { it.treeId() == id }", access)
        self.assertIn("currentCoroutineContext().ensureActive()", read("console/LiveConsoleEngine.kt"))
    def test_rotation_privacy_and_bounds(self):
        tracker = read("console/ConsoleSession.kt")
        history = read("console/ConsoleHistory.kt")
        self.assertIn("a.identity != b.identity || b.size < a.size", tracker)
        self.assertIn("a.prefix[i] != b.prefix[i]", tracker)
        self.assertIn("next.bytes.indexOfLast", tracker)
        self.assertIn("MAX_TEXT_BYTES = 256 * 1024", tracker)
        self.assertIn("const val LIMIT = 12", history)
        self.assertIn("atomic.finishWrite(stream)", history)
        self.assertNotIn("uri", history.lower())
        self.assertIn("clearExcept", history)
if __name__ == "__main__": unittest.main()
