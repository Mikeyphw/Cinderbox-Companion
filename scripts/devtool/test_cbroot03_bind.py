import json
import pathlib
import sys
import tempfile
import unittest

import test_cbroot02 as r
sys.path.insert(0,str(r.ROOT/'scripts'))
import cb_root03_bind_runner as b

class BindReceipt(unittest.TestCase):
    def setUp(self):
        f=r.Hf02LabelTests()
        self.pre=r.a.phase(f.receipt('prepare'),'prepare')
        self.prior=r.a.assess(f.receipt('prepare'),f.receipt('capture'),r.log(),f.receipt('capture',11,200),r.log(11,200))
        self.cap=f.receipt('capture',12,300)
        self.before=r.a.phase(self.cap,'capture')
        self.fields={'boot':self.before[0]['boot'],'namespace':'mnt:[42]','pid':'12','start':'300','uid':'12345','target':b.TARGET,'original':'1:10','store':'2:30','preflight':'PASS','mount_id':'99','mounted_node':'2:20','source_node':'2:20','linked_node':'2:30','restored':'1:10','cleanup':'COMPLETE','report_wait':'AUTO','clone_payload':'PASS','clone_post':'PASS','fixture_store':'2:31','config_node':'2:32','clone_path':'/data/user/0/com.game.cinderbox/files/cb-bind01-0123456789abcdef/store'}

    def receipt(self, **changes):
        fields=dict(self.fields,**changes)
        return '\n'.join([*(b.BIND_MARK+k+'\t'+v for k,v in fields.items()),b.BIND_MARK+'bind\tACTIVE',b.BIND_MARK+'bind\tCAPTURED',self.cap,r.log(12,300)])

    def assess(self, receipt):
        return b.assess_bind(receipt,self.pre,self.prior,self.before)

    def test_success(self):
        x=self.assess(self.receipt())
        self.assertEqual(x['root03_bind'],'ISOLATED_BIND_LINKED_MOD_LOADING_PROVEN')
        self.assertFalse(x['production_storage_admitted'])
        self.assertFalse(x['native_redirect_proven'])

    def test_failed_guard(self):
        for changes in ({'clone_post':'FAIL'},{'fixture_store':'2:30'},{'clone_path':'/data/local/tmp/store'},{'report_wait':'MANUAL'},{'cleanup':'UNKNOWN_MOUNT_RETAINED'},{'restored':'1:11'},{'namespace':'mnt:[43]'},{'pid':'11'},{'source_node':'2:21'},{'linked_node':'2:11'},{'target':'/data/local/tmp/Mods'},{'mount_id':'99\t100'},{'preflight':'FAIL'}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                self.assess(self.receipt(**changes))

    def test_duplicates_and_missing_report(self):
        with self.assertRaises(ValueError): self.assess(self.receipt()+'\n'+b.BIND_MARK+'cleanup\tCOMPLETE')
        with self.assertRaises(ValueError): self.assess(self.receipt().replace(r.log(12,300),''))
        with self.assertRaises(ValueError): self.assess(self.receipt().replace(r.log(12,300),r.log(12,300,redirect=True)))

    def test_actual_store_resolution(self):
        raw=json.loads(r.log(12,300).split('CB_ROOT02_REPORT ',1)[1])
        raw['paths']['probe_directory']=self.fields['clone_path']
        raw['paths']['probe_from_fixture']=False
        self.assess(self.receipt().replace(r.log(12,300),'CB_ROOT02_REPORT '+json.dumps(raw)))

    def reboot(self):
        old=self.pre[0]['boot']
        new='e31dfe7b-6e06-4701-b539-da74d3853507'
        self.cap=self.cap.replace(old,new).replace('12\t300\t','12\t30\t')
        self.before=r.a.phase(self.cap,'capture')
        self.fields.update(boot=new,start='30')
        return self.receipt().replace(r.log(12,300),r.log(12,30))

    def test_reboot_reuses_intact_fixture_and_reset_ticks(self):
        result=self.assess(self.reboot())
        self.assertTrue(result['reboot_since_r3'])
        self.assertEqual(result['test_boot'],self.before[0]['boot'])

    def test_reboot_does_not_relax_current_boot_or_fixture(self):
        receipt=self.reboot()
        for changed in (receipt.replace(self.before[0]['boot'],self.pre[0]['boot']),
                        receipt.replace(self.pre[0]['fixture_sha256'],'d'*64),
                        receipt.replace(self.pre[1][0],'d'*64)):
            with self.assertRaises(ValueError): self.assess(changed)
        for field,value in [('uid','12346'),('sdk','35'),('fixture_sha256','d'*64),('token','d'*32),('parent_context','u:object_r:app_data_file:s0:c3,c4')]:
            changed=(dict(self.before[0],**{field:value}),self.before[1],self.before[2])
            with self.assertRaisesRegex(ValueError,field): b.compare_identity(self.pre,changed,allow_reboot=True)

    def test_same_boot_stale_process_still_refused(self):
        stale=(self.before[0],self.before[1],{12:('30','mnt:[42]',self.prior['second']['selinux_context'])})
        with self.assertRaisesRegex(ValueError,'fresh launcher'): b.fresh_launcher(self.pre,stale,self.prior)

    def test_original_fixture_not_written(self):
        s=(r.ROOT/'scripts/cb_root03_bind_device.sh').read_text()
        self.assertIn('chown "$uid:$uid" "$store/config.json"',s)
        self.assertIn('clone_equal marker CinderboxRootProbe02.dll manifest.json config.json',s)
        self.assertNotIn('chmod 0644 "$fixture_store',s)
        self.assertNotIn('rm "$fixture_store',s)

    def test_shell_restricted(self):
        s=(r.ROOT/'scripts/cb_root03_bind_device.sh').read_text()
        self.assertEqual(s.count('mount --bind "$source" "$target"'),1)
        self.assertNotIn('rm -rf',s)
        self.assertNotIn('umount -',s)
        self.assertNotIn('setenforce ',s)
        for guard in ('NAMESPACE_NOT_EXCLUSIVE','SHARED_PROPAGATION','EXISTING_OR_NESTED_MOUNT','INIT_NAMESPACE','PRE_MOUNT_GUARD','ORIGINAL_NOT_RESTORED'):
            self.assertIn(guard,s)

class LauncherRecords(unittest.TestCase):
    # Exact Android 16 output shape from the user's launcher-only diagnostics.
    launcher = """  * Task{aaebaa8 #343 type=standard A=10269:com.game.cinderbox U=0 visible=false visibleRequested=false mode=fullscreen translucent=true sz=1}
    mLastPausedActivity: ActivityRecord{74246831 u0 com.game.cinderbox/.launcher.LauncherActivity t343}
    * Hist  #0: ActivityRecord{74246831 u0 com.game.cinderbox/.launcher.LauncherActivity t343}
      packageName=com.game.cinderbox processName=com.game.cinderbox
      app=ProcessRecord{482b4bb 23281:com.game.cinderbox/u0a269}
      Intent { flg=0x10000000 xflg=0x4 cmp=com.game.cinderbox/.launcher.LauncherActivity }
      mActivityComponent=com.game.cinderbox/.launcher.LauncherActivity
      windows=[Window{6777afa u0 com.game.cinderbox/com.game.cinderbox.launcher.LauncherActivity}]
      * Task{aaebaa8 #343 type=standard A=10269:com.game.cinderbox U=0 visible=false visibleRequested=false mode=fullscreen translucent=true sz=1}
        * ActivityRecord{74246831 u0 com.game.cinderbox/.launcher.LauncherActivity t343}
        source=ActivityRecord{81856336 u0 com.game.cinderbox/crc6457ada2a4a424b996.MainActivity t339} SCREEN_ORIENTATION_USER_LANDSCAPE
        source=ActivityRecord{84601724 u0 com.game.cinderbox/crc6457ada2a4a424b996.MainActivity t342} SCREEN_ORIENTATION_USER_LANDSCAPE
"""
    game = """
    * Hist  #1: ActivityRecord{84601724 u0 com.game.cinderbox/crc6457ada2a4a424b996.MainActivity t342}
      app=ProcessRecord{482b4bb 23281:com.game.cinderbox/u0a269}
"""
    def run_detector(self, raw):
        import subprocess
        shell=(r.ROOT/'scripts/cb_root03_bind_device.sh').read_text()
        detector=shell.split('launcher_records() {',1)[1].split('\nlauncher_only() {',1)[0]
        return subprocess.run(['sh','-c','pkg=com.game.cinderbox; pid=23281; uid=10269; launcher_records() {'+detector+'\nlauncher_records'],input=raw,text=True,capture_output=True)

    def test_real_orientation_history_is_not_a_live_game(self):
        result=self.run_detector(self.launcher)
        self.assertEqual(result.returncode,0,result.stdout+result.stderr)
        self.assertIn('records=1 nonlauncher=0 app_records=1 pid_matches=1',result.stdout)

    def test_actual_game_or_duplicate_live_activity_refused(self):
        for raw in (self.game,self.launcher+self.game,self.launcher+self.launcher,self.launcher.replace('.launcher.LauncherActivity','.OtherActivity')):
            with self.subTest(raw=raw): self.assertNotEqual(self.run_detector(raw).returncode,0)

    def test_missing_activity_or_wrong_process_refused(self):
        for raw in ('',self.launcher.replace('23281:','23282:'),self.launcher.replace('/u0a269','/u0a270'),self.launcher.replace('u0 com.game','u1 com.game'),self.launcher.replace('app=ProcessRecord{482b4bb 23281:com.game.cinderbox/u0a269}','app=null')):
            with self.subTest(raw=raw): self.assertNotEqual(self.run_detector(raw).returncode,0)

    def test_full_class_name_accepted(self):
        raw=self.launcher.replace('com.game.cinderbox/.launcher.LauncherActivity','com.game.cinderbox/com.game.cinderbox.launcher.LauncherActivity')
        self.assertEqual(self.run_detector(raw).returncode,0)


class AutomaticWait(unittest.TestCase):
    def test_filters_current_compact_report_not_previous_or_similar_pid(self):
        import subprocess
        shell=(r.ROOT/'scripts/cb_root03_bind_device.sh').read_text()
        detector=shell.split('report_filter() {',1)[1].split('\ncurrent_reports() {',1)[0]
        def compact(pid,start,token=r.TOKEN,ns='mnt:[42]'):
            raw=json.loads(r.log(pid,start).split('CB_ROOT02_REPORT ',1)[1])
            raw.update(token=token,mount_namespace=ns)
            return 'CB_ROOT02_REPORT '+json.dumps(raw,separators=(',',':'))
        good=compact(12,300)
        lines=[compact(11,200),compact(123,300),compact(12,3000),compact(12,300,'b'*32),compact(12,300,ns='mnt:[43]'),good]
        proc=subprocess.run(['sh','-c','token='+r.TOKEN+'; pid=12; start=300; ns="mnt:[42]"; report_filter() {'+detector+'\nreport_filter'],input='\n'.join(lines)+'\n',text=True,capture_output=True)
        self.assertEqual(proc.returncode,0,proc.stderr)
        self.assertEqual(proc.stdout.strip(),good)

    def test_no_terminal_read_and_bounded_wait(self):
        shell=(r.ROOT/'scripts/cb_root03_bind_device.sh').read_text()
        self.assertNotIn('read -r -t',shell)
        for guard in ('PREEXISTING_CURRENT_REPORT','PROBE_REPORT_TIMEOUT','deadline=$((deadline+300))','emit report_wait AUTO'):
            self.assertIn(guard,shell)
        self.assertIn('stdin=subprocess.DEVNULL',(r.ROOT/'scripts/cb_root03_bind_runner.py').read_text())


if __name__=='__main__': unittest.main()
