import importlib.util
import json
from pathlib import Path
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[2]
spec = importlib.util.spec_from_file_location("cb_root01_assess", ROOT / "scripts/cb_root01_assess.py")
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)
TOKEN = "a" * 32
HASH = "b" * 64
CTX = "u:r:untrusted_app:s0:c1,c2"


def phase(name, token=TOKEN, uid="10123", digest=HASH):
    rows = [("protocol", "1"), ("phase", name), ("token", token)]
    if name != "cleanup":
        rows += [("package", "com.game.cinderbox"), ("user", "0"), ("uid", uid),
                 ("sdk", "36"), ("selinux", "Enforcing"), ("root_namespace", "mnt:[10]"),
                 ("apk_sha256", digest)]
    if name == "prepare":
        rows += [("candidate_mount", "1,1:2,ext4"), ("root_symlink", "PASS"), ("isolated_bind", "PASS")]
    elif name == "capture":
        rows += [("process", "42", "1234", "mnt:[11]", CTX, "1,1:2,ext4", "2,0:3,fuse", "PASS")]
    rows.append(("result", {"prepare": "PREPARED", "capture": "CAPTURED", "cleanup": "CLEANED"}[name]))
    return "\n".join("CB_ROOT01\t" + "\t".join(row) for row in rows)


def report(**changes):
    data = {"protocol": 1, "version": "1.0.0", "token": TOKEN, "pid": 42,
            "uid": 10123, "euid": 10123, "start": "1234", "mount_namespace": "mnt:[11]", "selinux_context": CTX,
            "findings": {key: "PASS" for key in module.FINDINGS},
            "app_cache_scratch": {"status": "PASS", "cleaned": True}}
    data.update(changes)
    return "[12:00:00 INFO Probe] CB_ROOT01_REPORT " + json.dumps(data)


class Root01Contract(unittest.TestCase):
    def test_positive_is_not_production_bind_permission(self):
        result = module.assess(phase("prepare"), phase("capture"), report(), phase("cleanup"))
        self.assertEqual(result["outcome"], "APP_POSIX_READ_AND_LINK_TRAVERSAL_PROVEN")
        self.assertTrue(result["fixture_cleanup_confirmed"])
        self.assertFalse(result["app_context_bind_mount_proven"])
        self.assertFalse(result["production_mount_admitted"])

    def test_denied_path_and_cache_alternative(self):
        result = module.assess(phase("prepare"), phase("capture"),
            report(findings={key: "DENIED" for key in module.FINDINGS}))
        self.assertEqual(result["outcome"], "APP_CANDIDATE_NOT_ACCESSIBLE")
        self.assertIn("Private cache", result["recommendation"])
        self.assertFalse(result["fixture_cleanup_confirmed"])

    def test_link_read_not_identity(self):
        findings = {key: "PASS" for key in module.FINDINGS}
        findings["absolute_link"] = "UNAVAILABLE"
        result = module.assess(phase("prepare"), phase("capture"), report(findings=findings))
        self.assertIn("LINK_IDENTITY_UNCONFIRMED", result["outcome"])

    def test_wrong_uid_pid_reuse_namespace_context_apk_token_refused(self):
        for change in ({"uid": 0}, {"euid": 0}, {"pid": 43}, {"start": "1235"},
                       {"mount_namespace": "mnt:[99]"}, {"selinux_context": "u:r:su:s0"}, {"token": "c"*32}):
            with self.subTest(change=change), self.assertRaises(ValueError):
                module.assess(phase("prepare"), phase("capture"), report(**change))
        for capture in (phase("capture", uid="10124"), phase("capture", digest="d"*64), phase("capture", token="e"*32)):
            with self.assertRaises(ValueError):
                module.assess(phase("prepare"), capture, report())

    def test_duplicate_and_partial_evidence_refused(self):
        with self.assertRaises(ValueError):
            module.assess(phase("prepare"), phase("capture"), report()+"\n"+report())
        with self.assertRaises(ValueError):
            module.assess(phase("prepare").replace("PREPARED", "FAILED"), phase("capture"), report())
        with self.assertRaises(ValueError):
            module.assess(phase("prepare"), phase("capture"), report(), phase("cleanup", token="f"*32))

    def test_shell_and_managed_safety_contract(self):
        script = ROOT / "scripts/cb_root01_device.sh"
        subprocess.run(["sh", "-n", str(script)], check=True)
        s = script.read_text()
        self.assertIn("unshare -m", s)
        self.assertIn('mount --make-rprivate /', s)
        self.assertIn('[ "$current" != "$parent" ]', s)
        self.assertIn('nsenter -t "$pid" -m', s)
        self.assertNotIn("rm -rf", s)
        self.assertNotIn("setenforce", s)
        self.assertNotIn("chcon", s)
        self.assertNotIn("/data/user/", s)
        self.assertIn('chmod 0755 "$base" "$base/store" "$base/active" "$base/view"', s)
        managed = (ROOT / "bridge/CinderboxRootProbe/ProbeCore.cs").read_text()
        for field in ("/proc/self/status", "/proc/self/stat", "/proc/self/ns/mnt", "/proc/self/attr/current", "Environment.ProcessId"):
            self.assertIn(field, managed)
        self.assertNotIn("Process.Start", managed)
        self.assertNotIn("Directory.Delete(path, true)", managed)
        config = json.loads((ROOT / "bridge/CinderboxRootProbe/config.json").read_text())
        self.assertEqual(config, {"Token": ""})


if __name__ == "__main__":
    unittest.main()
