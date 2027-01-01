#!/usr/bin/env python3
"""Build a self-contained Termux CB-ROOT02–03 zipapp from the exact pinned SMAPI reference."""
import argparse,hashlib,json,pathlib,subprocess,tempfile,zipfile,zipapp,shutil
ROOT=pathlib.Path(__file__).resolve().parents[2]
PROJECT=ROOT/"bridge/CinderboxRootProbe02"
PIN="a82e0f2d700b5f5acf50025c44ef7fc373d16c197ebbb63eaa02d8b8fb2a27b9"
def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("--reference-zip",type=pathlib.Path,required=True);p.add_argument("--output",type=pathlib.Path,required=True);a=p.parse_args()
    with tempfile.TemporaryDirectory() as d:
        work=pathlib.Path(d);ref=work/"refs";ref.mkdir()
        with zipfile.ZipFile(a.reference_zip) as z:
            matches=[i for i in z.infolist() if pathlib.PurePosixPath(i.filename).name=="StardewModdingAPI.dll"]
            if len(matches)!=1 or matches[0].file_size>32*1024*1024:raise SystemExit("Invalid reference")
            b=z.read(matches[0])
        if hashlib.sha256(b).hexdigest()!=PIN:raise SystemExit("SMAPI reference SHA-256 mismatch")
        (ref/"StardewModdingAPI.dll").write_bytes(b)
        subprocess.run(["dotnet","run","--project",str(ROOT/"bridge/CinderboxRootProbe02.Tests"),"-c","Release"],check=True)
        out=work/"out"
        subprocess.run(["dotnet","build",str(PROJECT),"-c","Release","-o",str(out),f"-p:SmapiReferenceDir={ref}"],check=True)
        app=work/"app";app.mkdir()
        files={"device.sh":ROOT/"scripts/cb_root02_device.sh","README.md":ROOT/"docs/roadmap/CB-ROOT02-03.md","CinderboxRootProbe02.dll":out/"CinderboxRootProbe02.dll","manifest.json":PROJECT/"manifest.json","cb_root02_assess.py":ROOT/"scripts/cb_root02_assess.py","__main__.py":ROOT/"scripts/cb_root02_runner.py"}
        hashes={}
        for n,f in files.items():
            b=f.read_bytes();(app/n).write_bytes(b);hashes[n]=hashlib.sha256(b).hexdigest()
        (app/"payload-manifest.json").write_text(json.dumps({"protocol":2,"smapi_sha256":PIN,"sha256":hashes},indent=2)+"\n")
        a.output.parent.mkdir(parents=True,exist_ok=True)
        zipapp.create_archive(app,a.output,interpreter="/usr/bin/env python3",compressed=True)
        with zipfile.ZipFile(a.output) as z:
            assert z.testzip() is None
            for n,h in hashes.items():assert hashlib.sha256(z.read(n)).hexdigest()==h
        print(a.output,hashlib.sha256(a.output.read_bytes()).hexdigest())
if __name__=="__main__":main()
