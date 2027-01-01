"""MCM Cinderbox Compatibility installer; Termux / Python stdlib only."""
import argparse,hashlib,json,os,sys,tempfile,zipfile
from pathlib import Path
from patch import patch,sha,EXPECTED,MVID,HELPER
PATCHED="d229100b631a2be8dba11dc634ef212b22e86555b8dfd49c86e3c50a1e1f1086"
HELPER_FILE=HELPER+".dll"
PREVIOUS={
    "MCM-CB-1.0.0-candidate":"b49e1a4003d94b717f0d2d622ce01e0ad5b8c698d60f7a31902c1f5ad28ac5fd",
    "MCM-CB-1.1.0-candidate":"f1db19a7d6bc6942c29f39dd41f1bd464827cc8368278f1409cd9608c47138fa",
}
UID="palmhacker13.ModernConfigMenu"
def resource(name):
    with zipfile.ZipFile(sys.argv[0]) as z:return z.read(name)
def payload():
    manifest=json.loads(resource("payload.json"))
    for name,digest in manifest["sha256"].items():
        if sha(resource(name))!=digest:raise ValueError("embedded payload verification failed: "+name)
    data=resource("payload/"+HELPER_FILE)
    if not data.startswith(b"MZ"):raise ValueError("invalid helper DLL")
    return data,manifest
def identify(p):
    p=p.resolve()
    m=json.loads((p/"manifest.json").read_text())
    if m.get("UniqueID")!=UID or m.get("Version")!="2.5.2" or m.get("EntryDll")!="ModernConfigMenu.dll":
        raise ValueError("unqualified MCM manifest: "+str(p))
    if not (p/m["EntryDll"]).is_file():raise ValueError("MCM DLL not found")
    return p
def locate(explicit):
    if explicit:return identify(Path(explicit).expanduser())
    roots=[Path("/storage/emulated/0/StardewValley/desktop/Mods"),Path("/sdcard/StardewValley/desktop/Mods")]
    found=set()
    for root in roots:
        if not root.is_dir():continue
        for current,dirs,files in os.walk(root,followlinks=False):
            dirs[:]=[d for d in dirs if not d.startswith(".")]
            if "manifest.json" not in files:continue
            try:
                p=Path(current)
                if json.loads((p/"manifest.json").read_text()).get("UniqueID")==UID:found.add(p.resolve())
            except (OSError,ValueError):pass
    if len(found)!=1:raise ValueError("target MCM installation missing or ambiguous; use --mod-dir")
    return identify(found.pop())
def atomic(path,data,mode=None):
    fd,tmp=tempfile.mkstemp(prefix="."+path.name+".mcmcb-",dir=path.parent)
    p=Path(tmp)
    try:
        with os.fdopen(fd,"wb") as f:
            f.write(data);f.flush();os.fsync(f.fileno())
        if mode is not None:
            try:os.chmod(p,mode&0o777)
            except OSError:pass # FUSE may reject chmod; same-dir atomic rename remains mandatory
        if sha(p.read_bytes())!=sha(data):raise IOError("temporary file verification failed")
        os.replace(p,path)
        if sha(path.read_bytes())!=sha(data):raise IOError("post-publication verification failed")
    finally:
        if p.exists():p.unlink()
def backup_dir(target):
    key=sha(str(target).encode())[:24]
    root=Path.home()/".local/share/mcm-cb"/key
    return root
def main():
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument("action",choices=["status","verify","apply","rollback"])
    p.add_argument("--mod-dir",help="only needed if auto-discovery is ambiguous")
    p.add_argument("--game-closed",action="store_true",help="confirm Cinderbox is fully stopped")
    args=p.parse_args()
    data,manifest=payload();target=locate(args.mod_dir);dll=target/"ModernConfigMenu.dll";helper=target/HELPER_FILE
    orig=dll.read_bytes();current=sha(orig);expected_helper=sha(data)
    root=backup_dir(target);backup=root/"ModernConfigMenu.original.dll";journal=root/"state.json"
    print("Target:",target);print("DLL SHA-256:",current)
    print("Helper:",sha(helper.read_bytes()) if helper.exists() else "absent")
    if args.action=="status":
        print("State:", "original" if current==EXPECTED else "patched" if current==PATCHED and helper.exists() and sha(helper.read_bytes())==expected_helper else "unqualified or incomplete")
        return
    if args.action=="verify":
        if current==EXPECTED:
            transformed=patch(dll)
            if sha(transformed)!=PATCHED:raise ValueError("transform output mismatch")
            print("Verified source and deterministic transform; no files changed.")
        elif current==PATCHED and helper.exists() and sha(helper.read_bytes())==expected_helper:print("Verified installation.")
        else:raise ValueError("unqualified installation")
        return
    if not args.game_closed:raise ValueError("Close Cinderbox completely and pass --game-closed")
    if args.action=="apply":
        if current==PATCHED and helper.exists() and sha(helper.read_bytes())==expected_helper:
            print("Already installed.");return
        if current not in (EXPECTED,PATCHED):raise ValueError("unexpected DLL; no changes")
        state={"target":str(target),"original":EXPECTED,"patched":PATCHED,"helper":expected_helper,"release":manifest["release"]}
        previous=[{**state,"helper":digest,"release":release} for release,digest in PREVIOUS.items()]
        prior=json.loads(journal.read_text()) if journal.exists() else None
        existing=sha(helper.read_bytes()) if helper.exists() else None
        if prior is not None and prior not in [*previous,state]:raise ValueError("previous release journal conflict")
        if existing not in (None,expected_helper,*PREVIOUS.values()):raise ValueError("conflicting helper DLL")
        if existing in PREVIOUS.values() and prior not in [*previous,state]:raise ValueError("previous helper lacks verified journal")
        if current==PATCHED and (prior is None or not backup.exists() or existing is None):
            raise ValueError("patched installation lacks verified backup/journal/helper")
        if prior is not None and not backup.exists():raise ValueError("journal lacks original backup")
        if backup.exists() and sha(backup.read_bytes())!=EXPECTED:raise ValueError("backup conflict")
        transformed=patch(dll) if current==EXPECTED else orig
        if sha(transformed)!=PATCHED:raise ValueError("patched hash mismatch")
        root.mkdir(parents=True,exist_ok=True)
        if not backup.exists():atomic(backup,orig,0o600)
        # Publish journal first. An interruption leaves either exact old or new helper;
        # both are accepted on retry, never an unrecognized helper.
        atomic(journal,json.dumps(state,indent=2).encode(),0o600)
        if existing!=expected_helper:atomic(helper,data,dll.stat().st_mode)
        if current==EXPECTED:atomic(dll,transformed,dll.stat().st_mode)
        print("Installed. Backup:",backup)
        print("Physical test: open MCM, type in search, swipe, adjust a slider, exit, run mcm_cb_status.")
    elif args.action=="rollback":
        if not journal.exists() or not backup.exists():raise ValueError("verified rollback state missing")
        state=json.loads(journal.read_text())
        if state.get("target")!=str(target) or state.get("original")!=EXPECTED or sha(backup.read_bytes())!=EXPECTED:raise ValueError("backup identity mismatch")
        if current not in (EXPECTED,PATCHED):raise ValueError("installed DLL changed; refusing rollback")
        valid_states=(
            {"target":str(target),"original":EXPECTED,"patched":PATCHED,"helper":expected_helper,"release":manifest["release"]},
            *({"target":str(target),"original":EXPECTED,"patched":PATCHED,"helper":digest,"release":release} for release,digest in PREVIOUS.items()))
        if state not in valid_states:raise ValueError("unrecognized rollback journal")
        if helper.exists() and sha(helper.read_bytes()) not in (state["helper"],*PREVIOUS.values()):raise ValueError("helper changed; refusing rollback")
        if current==PATCHED:atomic(dll,backup.read_bytes(),dll.stat().st_mode)
        if helper.exists():helper.unlink()
        print("Original DLL restored; rollback evidence retained.")
if __name__=="__main__":
    try:main()
    except (OSError,ValueError,KeyError,zipfile.BadZipFile) as e:
        print("Stopped safely:",e,file=sys.stderr);sys.exit(1)
