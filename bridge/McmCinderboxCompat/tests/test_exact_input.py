"""Local-only test for the user-supplied binary; never upload the fixture."""
import sys, tempfile, unittest, pathlib, uuid
sys.path.insert(0,str(pathlib.Path(__file__).resolve().parents[1]/"delivery"))
from patch import patch,sha,EXPECTED
from metadata import Meta,U
source=pathlib.Path(sys.argv.pop(1)) if len(sys.argv)>1 else None
class Exact(unittest.TestCase):
 def test_all_original_il_and_identity(self):
  if source is None:self.skipTest("private DLL not provided")
  original=Meta(source)
  with tempfile.TemporaryDirectory() as d:
   p=pathlib.Path(d)/"patched.dll";p.write_bytes(patch(source));new=Meta(p)
   self.assertEqual(original.guid,new.guid)
   self.assertEqual(len(original.rows[6]),len(new.rows[6]))
   self.assertEqual(sha(p.read_bytes()),"d229100b631a2be8dba11dc634ef212b22e86555b8dfd49c86e3c50a1e1f1086")
   for i,r in enumerate(original.rows[6][1:],1):
    self.assertEqual(original.token(0x06000000|i),new.token(0x06000000|i))
    if not r[0]:continue
    def code(m,row):
     o=m.rva(row[0]);h=m.b[o];return m.b[o+1:o+1+(h>>2)] if h&3==2 else m.b[o+12:o+12+U(m.b,o+4,4)]
    a=code(original,r);b=code(new,new.rows[6][i])
    if i==0x78:
     self.assertEqual(b[7:],a);self.assertEqual(list(new.il(i))[0][2],"McmCinderboxCompat.Bootstrap::Install")
    else:self.assertEqual(a,b,f"IL changed: {i}")
   self.assertEqual(len(new.rows[35]),len(original.rows[35])+1)
   with self.assertRaises(ValueError):patch(p)
if __name__=="__main__":unittest.main()
