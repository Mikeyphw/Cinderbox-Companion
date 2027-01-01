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
        self.fields={'namespace':'mnt:[42]','pid':'12','start':'300','uid':'12345','target':b.TARGET,'original':'1:10','store':'2:30','preflight':'PASS','mount_id':'99','mounted_node':'2:20','source_node':'2:20','linked_node':'2:30','restored':'1:10','cleanup':'COMPLETE'}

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

    def test_shell_restricted(self):
        s=(r.ROOT/'scripts/cb_root03_bind_device.sh').read_text()
        self.assertEqual(s.count('mount --bind "$source" "$target"'),1)
        self.assertNotIn('rm -rf',s)
        self.assertNotIn('umount -',s)
        self.assertNotIn('setenforce ',s)
        for guard in ('NAMESPACE_NOT_EXCLUSIVE','SHARED_PROPAGATION','EXISTING_OR_NESTED_MOUNT','INIT_NAMESPACE','PRE_MOUNT_GUARD','ORIGINAL_NOT_RESTORED'):
            self.assertIn(guard,s)

if __name__=='__main__': unittest.main()
