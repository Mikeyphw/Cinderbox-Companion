import json
from pathlib import Path
import subprocess
import sys
import unittest

REPO = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(REPO / "scripts"))
import cb_root02_assess as m
TOKEN = "a" * 32
LABEL = "u:object_r:app_data_file:s0:c1,c2"
CTX = "u:r:untrusted_app:s0:c1,c2"


def evidence(phase, *, root_label=LABEL, uid="10123", digest="b"*64, mode="Enforcing", start=None):
    rows = {"protocol": "2", "phase": phase, "token": TOKEN, "package": "com.game.cinderbox",
            "user": "0", "uid": uid, "sdk": "36", "selinux": mode, "root_namespace": "mnt:[10]",
            "result": m.PHASES[phase], "apk_sha256": digest}
    lines = [f"CB_ROOT02\t{k}\t{v}" for k,v in rows.items()]
    if phase.startswith("capture"):
        lines.append(f"CB_ROOT02\tprocess\t42\t{start or (100 if phase == 'capture-create' else 200)}\tmnt:[11]\t{CTX}")
    for name in sorted(m.APP if phase == "capture-create" else set() if phase == "cleanup" else m.APP | m.ROOT):
        lines.append(f"CB_ROOT02\tmeta\t{name}\t10123:10123\t{root_label if name in m.ROOT else LABEL}")
    return "\n".join(lines)


def report(phase, *, denied=False, start=None, token=TOKEN, uid=10123):
    app = {k: "PASS" for k in m.FINDINGS}
    app["root_marker"] = "NOT_TESTED"
    root = {k: "PASS" for k in m.FINDINGS} if phase == "verify" else None
    if denied: root["relative"] = "DENIED"
    return "CB_ROOT02_REPORT " + json.dumps({
        "protocol":2, "version":"1.0.0", "token":token, "phase":phase,
        "identity":{"pid":42,"uid":uid,"euid":uid,"start":str(start or (100 if phase=="create" else 200)),
                    "mount_namespace":"mnt:[11]","selinux_context":CTX},
        "result":{"status":"MEASURED","app":app,"root":root}})


def args():
    return [evidence(p) for p in m.PHASES] + [report("create"), report("verify")]


class Root02(unittest.TestCase):
    def test_positive_does_not_admit_deployment(self):
        result = m.assess(*args())
        self.assertTrue(result["private_root_managed_fixture_qualified"])
        self.assertFalse(result["production_mount_admitted"])
        self.assertFalse(result["smapi_mods_redirection_proven"])

    def test_root_denied_and_wrong_label(self):
        a = args(); a[-1] = report("verify", denied=True)
        self.assertFalse(m.assess(*a)["private_root_managed_fixture_qualified"])
        a = args(); a[1] = evidence("stage", root_label="UNAVAILABLE"); a[2] = evidence("capture-verify", root_label="UNAVAILABLE")
        self.assertFalse(m.assess(*a)["private_root_managed_fixture_qualified"])

    def test_mismatched_process_or_restart_or_identity(self):
        for i, value in [(2,evidence("capture-verify",digest="c"*64)),
                         (5,report("verify",uid=0)), (5,report("verify",token="f"*32)),
                         (5,report("verify",start=100)), (3,evidence("cleanup").replace("CLEANED","FAILED")),
                         (4,report("create")+"\n"+report("create"))]:
            a = args(); a[i] = value
            with self.subTest(i=i), self.assertRaises(ValueError): m.assess(*a)
        a=args(); a[2]=evidence("capture-verify",start=100); a[5]=report("verify",start=100)
        with self.assertRaises(ValueError): m.assess(*a)

    def test_shell_portability_and_safety(self):
        for script in ("cb_root01_device.sh", "cb_root02_device.sh"):
            subprocess.run(["sh","-n",str(REPO/"scripts"/script)],check=True)
        first=(REPO/"scripts/cb_root01_device.sh").read_text()
        self.assertNotIn("{1,256}",first)
        fn=next(line for line in first.splitlines() if line.startswith("valid_context()"))
        for value, expected in [("a"*256,0),("a"*257,1),("",1),("u:r:untrusted_app:s0:c1,c2",0),("a/b",1)]:
            self.assertEqual(subprocess.run(["sh","-c",fn+'; valid_context "$1"',"test",value]).returncode,expected)
        root=(REPO/"scripts/cb_root02_device.sh").read_text()
        for unsafe in ("rm -rf","setenforce ","chcon ","restorecon ","mount --bind","nsenter -"):
            self.assertNotIn(unsafe,root.replace("# Observe inherited labels; no chcon, restorecon, policy change or mount.",""))
        self.assertIn("PACKAGE_STILL_RUNNING",root)
        self.assertIn('chown -h "$uid:$gid"',root)
        self.assertIn('rmdir "$base/root"',root)
        self.assertEqual(json.loads((REPO/"bridge/CinderboxPrivateProbe/config.json").read_text()),{"Token":"","Phase":""})


if __name__ == "__main__":
    unittest.main()
