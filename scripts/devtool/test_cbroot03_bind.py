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
        self.fields={'boot':self.before[0]['boot'],'namespace':'mnt:[42]','pid':'12','start':'300','uid':'12345','target':b.TARGET,'original':'1:10','store':'2:30','preflight':'PASS','mount_id':'99','mounted_node':'2:20','source_node':'2:20','linked_node':'2:30','restored':'1:10','cleanup':'COMPLETE'}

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
        for changes in ({'cleanup':'UNKNOWN_MOUNT_RETAINED'},{'restored':'1:11'},{'namespace':'mnt:[43]'},{'pid':'11'},{'source_node':'2:21'},{'linked_node':'2:11'},{'target':'/data/local/tmp/Mods'},{'mount_id':'99\t100'},{'preflight':'FAIL'}):
            with self.subTest(changes=changes), self.assertRaises(ValueError):
                self.assess(self.receipt(**changes))

    def test_duplicates_and_missing_report(self):
        with self.assertRaises(ValueError): self.assess(self.receipt()+'\n'+b.BIND_MARK+'cleanup\tCOMPLETE')
        with self.assertRaises(ValueError): self.assess(self.receipt().replace(r.log(12,300),''))
        with self.assertRaises(ValueError): self.assess(self.receipt().replace(r.log(12,300),r.log(12,300,redirect=True)))

    def test_actual_store_resolution(self):
        raw=json.loads(r.log(12,300).split('CB_ROOT02_REPORT ',1)[1])
        raw['paths']['probe_directory']=r.FIX+'/store'
        raw['paths']['probe_from_fixture']=True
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

    def test_shell_restricted(self):
        s=(r.ROOT/'scripts/cb_root03_bind_device.sh').read_text()
        self.assertEqual(s.count('mount --bind "$source" "$target"'),1)
        self.assertNotIn('rm -rf',s)
        self.assertNotIn('umount -',s)
        self.assertNotIn('setenforce ',s)
        for guard in ('NAMESPACE_NOT_EXCLUSIVE','SHARED_PROPAGATION','EXISTING_OR_NESTED_MOUNT','INIT_NAMESPACE','PRE_MOUNT_GUARD','ORIGINAL_NOT_RESTORED'):
            self.assertIn(guard,s)

if __name__=='__main__': unittest.main()
