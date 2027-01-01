import hashlib,json,pathlib,sys,zipfile
src=pathlib.Path(__file__).parent
dll=pathlib.Path(sys.argv[1]);out=pathlib.Path(sys.argv[2])
files={n:(src/n).read_bytes() for n in ("__main__.py","patch.py","metadata.py")}
files["payload/McmCinderboxCompat.dll"]=dll.read_bytes()
if not files["payload/McmCinderboxCompat.dll"].startswith(b"MZ"):raise ValueError("DLL missing")
manifest={"release":"MCM-CB-1.2.0-candidate","sha256":{k:hashlib.sha256(v).hexdigest() for k,v in files.items()},"original_sha256":"1d8ade222590fb4a643d243530742e01962e00d210435ea2a7fcf30e3430caf5","mvid":"6e336f71-0873-4ac2-bc50-f514b8629bda"}
files["payload.json"]=json.dumps(manifest,indent=2,sort_keys=True).encode()
with zipfile.ZipFile(out,"w",zipfile.ZIP_DEFLATED,compresslevel=9) as z:
 for n,b in sorted(files.items()):
  i=zipfile.ZipInfo(n,(2027,1,1,0,0,0));i.compress_type=zipfile.ZIP_DEFLATED;z.writestr(i,b)
with zipfile.ZipFile(out) as z:assert z.testzip() is None
print(hashlib.sha256(out.read_bytes()).hexdigest(),out.name)
