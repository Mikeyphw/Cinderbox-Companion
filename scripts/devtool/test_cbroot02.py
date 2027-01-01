import importlib.util
import json
import pathlib
import unittest

ROOT=pathlib.Path(__file__).resolve().parents[2]
spec=importlib.util.spec_from_file_location("assess", ROOT/"scripts/cb_root02_assess.py")
a=importlib.util.module_from_spec(spec);spec.loader.exec_module(a)
TOKEN="a"*32
FIX="/data/user/0/com.game.cinderbox/files/cb-root02-"+TOKEN
def phase(kind, pid=10, start=100, digest="b"*64,context="u:r:untrusted_app:s0:c1,c2",selinux="Enforcing"):
    v={"protocol":"2","phase":kind,"token":TOKEN,"package":"com.game.cinderbox","user":"0","uid":"12345","sdk":"36","selinux":selinux,"boot":"12345678-1234-1234-1234-123456789abc","fixture_sha256":digest,"result":{"prepare":"PREPARED","capture":"CAPTURED","cleanup":"CLEANED"}[kind]}
    lines=[f"CB_ROOT02\t{k}\t{x}" for k,x in v.items()]
    lines.append("CB_ROOT02\tapk_sha256\t"+"c"*64)
    if kind=="capture":lines.append(f"CB_ROOT02\tprocess\t{pid}\t{start}\tmnt:[42]\t{context}")
    return "\n".join(lines)
def log(pid=10,start=100,redirect=False,failed=None,forged=False):
    f={k:"PASS" for k in a.FINDINGS}
    if failed:f[failed]="DENIED"
    p={"smapi_mvid":a.PIN,"smapi_identity":"StardewModdingAPI, Version=4.5.2.5","actual_mods_path":FIX+"/mods" if redirect else "/storage/emulated/0/StardewValley/desktop/Mods","android_default_mods_path":"/storage/emulated/0/StardewValley/desktop/Mods","probe_directory":FIX+"/store" if redirect else "/storage/emulated/0/StardewValley/desktop/Mods/CinderboxRootProbe02","actual_matches_fixture":redirect,"probe_from_fixture":redirect,"redirect_observed":redirect or forged,"env_override_present":redirect,"env_matches_fixture":redirect,"arg_override_present":False,"arg_matches_fixture":False}
    return "CB_ROOT02_REPORT "+json.dumps({"protocol":2,"version":"1.0.0","token":TOKEN,"pid":pid,"uid":12345,"euid":12345,"start":str(start),"mount_namespace":"mnt:[42]","selinux_context":"u:r:untrusted_app:s0:c1,c2","findings":f,"paths":p})
class Root02(unittest.TestCase):
    def assess(self, first=None, second=None, second_log=None, **kwargs):
        return a.assess(phase("prepare"),first or phase("capture"),log(),second or phase("capture",11,200),second_log or log(11,200),**kwargs)
    def test_two_processes_and_cleanup(self):
        r=self.assess(cleanup=phase("cleanup"))
        self.assertEqual(r["root02"],"PRIVATE_ROOT_CREATED_LINKS_RESTART_PROVEN")
        self.assertTrue(r["fixture_cleanup_confirmed"])
        self.assertFalse(r["native_redirect_proven"])
        self.assertFalse(r["production_storage_admitted"])
    def test_root_link_failure_uid_fallback(self):
        r=self.assess(second_log=log(11,200,failed="root-relative"))
        self.assertEqual(r["root02"],"PRIVATE_UID_LINKS_RESTART_PROVEN")
    def test_uid_failure(self):
        r=self.assess(second_log=log(11,200,failed="uid-relative"))
        self.assertEqual(r["root02"],"PRIVATE_LINKS_NOT_QUALIFIED")
    def test_duplicate_process(self):
        with self.assertRaises(ValueError):self.assess(second=phase("capture"),second_log=log())
    def test_changed_fixture(self):
        with self.assertRaises(ValueError):self.assess(second=phase("capture",11,200,digest="d"*64))
    def test_wrong_context(self):
        with self.assertRaises(ValueError):self.assess(second=phase("capture",11,200,context="u:r:root:s0"))
    def test_redirect_proven(self):
        r=self.assess(redirect=phase("capture",12,300),redirect_log=log(12,300,redirect=True))
        self.assertTrue(r["native_redirect_proven"])
        self.assertFalse(r["production_storage_admitted"])
    def test_forged_flag_refused(self):
        with self.assertRaises(ValueError):self.assess(redirect=phase("capture",12,300),redirect_log=log(12,300,forged=True))
    def test_redirect_not_proven_on_normal_path(self):
        self.assertFalse(self.assess(redirect=phase("capture",12,300),redirect_log=log(12,300))["native_redirect_proven"])
    def test_cleanup_must_match(self):
        with self.assertRaises(ValueError):self.assess(cleanup=phase("cleanup",digest="d"*64))
    def test_shell_safe_scope(self):
        s=(ROOT/"scripts/cb_root02_device.sh").read_text()
        for forbidden in ("rm -rf","setenforce ","mount --bind","nsenter ","restorecon ","pm clear"):
            self.assertNotIn(forbidden,s)
        for required in ('stopped; verify_payload','[ "$fp" = "$4" ]','chown -h','same_link','mkdir "$base"'):
            self.assertIn(required,s)

class Hf01Recovery(unittest.TestCase):
    def test_android_context_shell_allowlist(self):
        import subprocess
        source=(ROOT/"scripts/cb_root02_device.sh").read_text()
        function=source.split("valid_context() {",1)[1].split("\n}",1)[0]
        for value, expected in [("u:r:untrusted_app:s0:c1,c2",True),("a"*256,True),("a"*257,False),("",False),("a/b",False),("a\nb",False)]:
            r=subprocess.run(["sh","-c","valid_context() {"+function+"\n}\nvalid_context \"$1\"","test",value])
            self.assertEqual(r.returncode==0,expected,value)
    def test_preserves_known_failure_and_refuses_other_failures(self):
        import tempfile,sys
        sys.path.insert(0,str(ROOT/"scripts"))
        try:
            import cb_root02_runner as runner
            err="grep: bad regex '^[A-Za-z0-9_:,.-]{1,256}$': invalid repetition count(s)\n"
            bad=phase("capture").splitlines()
            bad="\n".join(line for line in bad if not line.startswith("CB_ROOT02\tprocess\t")).replace("CB_ROOT02\tresult\tCAPTURED","CB_ROOT02\terror\tNO_APP_PROCESS")
            with tempfile.TemporaryDirectory() as d:
                kit=pathlib.Path(d);(kit/"first.tsv").write_text(bad);(kit/"first.stderr.txt").write_text(err)
                with self.assertRaises(ValueError):runner.preserve_regex_failure(kit,"first",a.phase(phase("prepare",digest="d"*64),"prepare"))
                self.assertTrue((kit/"first.tsv").exists())
                runner.preserve_regex_failure(kit,"first",a.phase(phase("prepare"),"prepare"))
                archives=list(kit.glob("first.failed-hf01-*"));self.assertEqual(len(archives),1)
                self.assertEqual((archives[0]/"first.tsv").read_text(),bad)
                self.assertEqual((archives[0]/"first.stderr.txt").read_text(),err)
                self.assertFalse((kit/"first.tsv").exists())
                (kit/"first.tsv").write_text(bad);(kit/"first.stderr.txt").write_text("unrelated")
                with self.assertRaises(ValueError):runner.preserve_regex_failure(kit,"first",a.phase(phase("prepare"),"prepare"))
                self.assertTrue((kit/"first.tsv").exists())
        finally:sys.path.pop(0)

class Hf02LabelTests(unittest.TestCase):
    label="u:object_r:app_data_file:s0:c1,c2"
    def receipt(self,kind,pid=10,start=100,drift=False):
        rows=[phase(kind,pid,start),"CB_ROOT02\tlabel_mode\tapp-parent-links","CB_ROOT02\tparent_context\t"+self.label]
        rows += ["CB_ROOT02\tlabel_"+x+"\t"+("u:object_r:app_data_file:s0" if drift and x=="uid-relative" else self.label) for x in a.LINKS]
        if kind=="prepare":rows += ["CB_ROOT02\tbefore_"+x+"\tu:object_r:app_data_file:s0" for x in a.LINKS]
        return "\n".join(rows)
    def test_verified_label_transition_two_restarts(self):
        r=a.assess(self.receipt("prepare"),self.receipt("capture"),log(),self.receipt("capture",11,200),log(11,200))
        self.assertEqual(r["root02"],"PRIVATE_ROOT_CREATED_LINKS_RESTART_PROVEN")
        self.assertEqual(r["label_mode"],"app-parent-links")
        self.assertTrue(r["label_evidence"]["changed"])
        self.assertTrue(r["label_evidence"]["verified_across_restarts"])
        self.assertFalse(r["native_redirect_proven"])
        self.assertFalse(r["production_storage_admitted"])
    def test_drift_or_missing_mode_refused(self):
        with self.assertRaises(ValueError): a.phase(self.receipt("capture",drift=True),"capture")
        with self.assertRaises(ValueError): a.same_identity(a.phase(self.receipt("prepare"),"prepare"),a.phase(phase("capture"),"capture"))
    def test_process_categories_mismatch_refused(self):
        self.label="u:object_r:app_data_file:s0:c99,c100"
        cap=a.phase(self.receipt("capture"),"capture")
        with self.assertRaises(ValueError):a.report(log(),cap)
    def test_relabel_is_scoped_and_nonrecursive(self):
        shell=(ROOT/"scripts/cb_root02_device.sh").read_text()
        self.assertEqual(shell.count('chcon -h "$parent_label" "$path"'),1)
        self.assertNotIn("chcon -R",shell)
        label= shell.split("label_new_links() {",1)[1].split("\nemit_labels()",1)[0]
        self.assertIn('targets_before=$(unchanged_targets)',label)
        self.assertIn('[ -L "$path" ] || die LINK_REPLACED',label)
        self.assertIn('fixture_ok || die FIXTURE_CHANGED_AFTER_LABEL',label)
        self.assertIn('if [ "$label_mode" = app-parent-links ]; then label_new_links; fi',shell)
