"""SC02 fixed source and confirmation contracts; no game storage or network access."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / "app/src/main/java/com/sdvsync"
def read(path): return (MAIN / path).read_text()

class LogBinding(unittest.TestCase):
    def test_kind_is_explicit_across_all_provider_paths(self):
        access = read("console/ConsoleLogAccess.kt")
        files = read("console/ConsoleLogFiles.kt")
        self.assertIn('prefs.getString("kind", "LIVE")', access)
        self.assertIn('found[kind.filename]', access)
        self.assertIn('ConsoleLogFiles.discover(selection.kind)', access)
        self.assertIn('readSmapiConsoleWindowFor(selection.kind == ConsoleLogKind.CRASH)', access)
        self.assertIn('root(selection.kind)', access)
        self.assertIn('kind?.let { listOf(it.filename) } ?: names', files)
        self.assertIn('File(Location.DESKTOP.folder(), it)', files)
        self.assertNotIn('ConsoleLogFiles.priority(it.log)', access)

    def test_upload_never_rediscover_or_fall_back(self):
        access = read("console/ConsoleLogAccess.kt").split("suspend fun completeLog", 1)[1].split("suspend fun read", 1)[0]
        self.assertIn('observed.documentUri', access)
        self.assertIn('when (observed.provider)', access)
        self.assertIn('treeDocument(it.uri, selection.kind)?.first == boundUri', access)
        self.assertIn('openSmapiLogUploadFor(selection.kind == ConsoleLogKind.CRASH)', access)
        self.assertIn('result.verifiedBytes(observed.log)', access)
        self.assertNotIn('"Direct", null', access)
        engine = read("console/LiveConsoleEngine.kt").split("suspend fun uploadCurrentLog", 1)[1]
        self.assertEqual(engine.count('checkTarget()'), 3) # declaration and pre/post read checks
        self.assertIn('target.sameSource(state.value.uploadTarget)', engine)
        screen = read("ui/screens/SmapiConsoleScreen.kt")
        self.assertIn('uploadConfirm = state.uploadTarget', screen)
        self.assertIn('engine.uploadCurrentLog(target)', screen)

    def test_only_additive_binder_and_fixed_root_tokens(self):
        aidl = (ROOT / 'app/src/main/aidl/com/sdvsync/fileaccess/IFileService.aidl').read_text()
        for line in ['readSmapiConsoleWindow() = 16;', 'openSmapiLogUpload() = 17;',
                     'readSmapiConsoleWindowFor(boolean crash) = 18;', 'openSmapiLogUploadFor(boolean crash) = 19;']:
            self.assertIn(line, aidl)
        root = read('fileaccess/RootConsoleReadProcess.kt')
        self.assertIn('"live", "crash"', root)
        self.assertIn('"upload-live", "upload-crash"', root)
        self.assertIn('else -> error("Invalid log selection")', root)
        self.assertIn('android.os.Process.myUid() == 0', root)

if __name__ == '__main__': unittest.main()
