"""Device-lab manifest and isolation source regression checks."""
from pathlib import Path
import unittest
from cbnx_device_lab_artifact import check_manifest, PACKAGE, LABEL

ROOT = Path(__file__).resolve().parents[2]


class DeviceLabTest(unittest.TestCase):
    def test_real_device_and_isolated_variants_are_distinct(self):
        gradle = (ROOT / "app/build.gradle.kts").read_text()
        device = gradle.split('create("cbnxDevice")', 1)[1].split("release {", 1)[0]
        isolated = gradle.split('create("cbnxLab")', 1)[1].split('create("cbnxDevice")', 1)[0]
        self.assertIn('applicationIdSuffix = ".cbnxdevice"', device)
        self.assertIn('buildConfigField("boolean", "CBNX_LAB", "false")', device)
        self.assertIn('buildConfigField("boolean", "CBNX_DEVICE_LAB", "true")', device)
        self.assertIn('initWith(getByName("debug"))', device)
        self.assertIn('applicationIdSuffix = ".cbnx06lab"', isolated)
        self.assertIn('buildConfigField("boolean", "CBNX_LAB", "true")', isolated)
        overlay = (ROOT / "app/src/cbnxDevice/AndroidManifest.xml").read_text()
        self.assertNotIn('tools:node="remove"', overlay)
        isolated_manifest = (ROOT / "app/src/cbnxLab/AndroidManifest.xml").read_text()
        self.assertIn('android.permission.MANAGE_EXTERNAL_STORAGE" tools:node="remove"', isolated_manifest)
        self.assertIn('rikka.shizuku.ShizukuProvider" tools:node="remove"', isolated_manifest)
        service = (ROOT / "app/src/main/java/com/sdvsync/fileaccess/ShizukuFileAccess.kt").read_text()
        self.assertIn("BuildConfig.APPLICATION_ID,\n                    FileService::class.java.name", service)
        detector = (ROOT / "app/src/main/java/com/sdvsync/fileaccess/FileAccessDetector.kt").read_text()
        self.assertIn("if (BuildConfig.CBNX_LAB) return ManualFileAccess()", detector)
        self.assertIn('isRootExplicitlyEnabled()', detector)
        workflow = (ROOT / ".github/workflows/cbnx-device-lab.yml").read_text()
        self.assertIn(":app:assembleCbnxDevice", workflow)
        self.assertIn("m16_debug_signing.py provision", workflow)
        self.assertIn("uses: ./.github/workflows/build.yml", workflow)
        self.assertIn("secrets: inherit", workflow)
        self.assertNotIn("adb install", workflow)
        self.assertNotIn("assembleRelease", workflow)

    def test_identity_and_permissions_must_all_match(self):
        badging = f"package: name='{PACKAGE}'\napplication-label:'{LABEL}'\napplication-debuggable\n"
        permissions = "uses-permission: name='android.permission.MANAGE_EXTERNAL_STORAGE'"
        manifest = f"rikka.shizuku.ShizukuProvider {PACKAGE}.shizuku {PACKAGE}.fileprovider"
        check_manifest(badging, permissions, manifest)
        for fields in (
            (badging.replace(PACKAGE, "com.sdvsync"), permissions, manifest),
            (badging.replace(PACKAGE, "com.sdvsync.cbnx06lab"), permissions, manifest),
            (badging.replace("application-debuggable", ""), permissions, manifest),
            (badging, "", manifest),
            (badging, permissions, manifest.replace(".shizuku", ".wrong")),
            (badging, permissions, manifest.replace(".fileprovider", ".wrong")),
        ):
            with self.assertRaises(ValueError):
                check_manifest(*fields)


if __name__ == "__main__":
    unittest.main()
