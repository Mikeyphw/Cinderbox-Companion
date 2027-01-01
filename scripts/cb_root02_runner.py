"""Self-contained opt-in Termux kit, delivered as a verified Python zipapp."""
import argparse,base64,hashlib,json,os,pathlib,secrets,shlex,subprocess,sys,zipfile,io,tempfile
import cb_root02_assess as assessor

DEFAULT="/sdcard/Download/CB-ROOT02-03"
LOG="/sdcard/StardewValley/desktop/ErrorLogs/SMAPI-latest.txt"
def digest(b):return hashlib.sha256(b).hexdigest()
def payload():
    with zipfile.ZipFile(sys.argv[0]) as z:
        manifest=json.loads(z.read("payload-manifest.json"))
        items={k:z.read(k) for k in manifest["sha256"]}
    if any(digest(items[k])!=v for k,v in manifest["sha256"].items()):raise ValueError("embedded payload checksum mismatch")
    return items
def write_new(path,data):
    with path.open("xb") as f:f.write(data);f.flush();os.fsync(f.fileno())
def state(kit):
    raw=json.loads((kit/"session.json").read_text())
    if not assessor.TOKEN.fullmatch(raw.get("token","")) or type(raw.get("user")) is not int or not 0<=raw["user"]<=99999:raise ValueError("invalid session")
    if raw.get("label_mode","none") not in {"none","app-parent-links"}:raise ValueError("invalid label mode")
    return raw
def launch_root(kit, name, phase, s, items, extras=()):
    dest=kit/(name+".tsv")
    if dest.exists():raise ValueError("receipt already exists; preserve it, do not rerun blindly: "+str(dest))
    script=items["device.sh"]
    dll=items["CinderboxRootProbe02.dll"];m=items["manifest.json"]
    if phase=="prepare":
        head=("write_embedded_payload() {\n  printf '%s' '"+base64.b64encode(dll).decode()+"' | base64 -d > \"$1/CinderboxRootProbe02.dll\" || return 1\n  printf '%s' '"+base64.b64encode(m).decode()+"' | base64 -d > \"$1/manifest.json\" || return 1\n}\n").encode()
        script=head+script
        extras=(digest(dll),digest(m))
    if s.get("label_mode")=="app-parent-links":extras=(*extras,"label-links")
    cmd=shlex.join(["/system/bin/sh","-s","--",phase,s["token"],str(s["user"]),*extras])
    # Shell bytes and payload are supplied over stdin, never executed from shared storage by root.
    proc=subprocess.run(["su","-c",cmd],input=script,stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=180)
    write_new(dest,proc.stdout)
    if proc.stderr:write_new(kit/(name+".stderr.txt"),proc.stderr[:65536])
    if proc.returncode:raise ValueError("root phase failed; preserve "+str(dest))
    assessor.phase(proc.stdout.decode(),phase)
    print(proc.stdout.decode(),end="")
def readlog(path,token):
    text=assessor.read(path)
    lines=[line for line in text.splitlines() if "CB_ROOT02_REPORT " in line]
    found=[]
    for line in lines:
        try: v=json.loads(line.split("CB_ROOT02_REPORT ",1)[1])
        except ValueError: continue
        if isinstance(v,dict) and v.get("token")==token:found.append(line)
    if len(found)!=1:raise ValueError("expected exactly one report for current token; ensure game reached title and log is current")
    return ("\n".join(found)+"\n").encode()
def preserve_regex_failure(kit,stage,pre):
    # Only recover the known HF01 read-only capture failure, never a prepare
    # or cleanup failure and never a successful or ambiguous receipt.
    receipt=kit/(stage+".tsv")
    stderr=kit/(stage+".stderr.txt")
    if (kit/(stage+".log")).exists() or (kit/"cleanup.tsv").exists():
        raise ValueError("capture already recorded or fixture cleaned")
    if not receipt.is_file() or not stderr.is_file() or receipt.is_symlink() or stderr.is_symlink():
        raise ValueError("matching failed receipt/stderr required")
    data=assessor.read(receipt,128*1024)
    err=assessor.read(stderr,65536)
    lines=data.splitlines()
    if lines.count("CB_ROOT02\tphase\tcapture")!=1 or lines.count("CB_ROOT02\terror\tNO_APP_PROCESS")!=1 or any(
        line.startswith(("CB_ROOT02\tprocess\t","CB_ROOT02\tresult\t")) for line in lines):
        raise ValueError("not the known pre-process capture failure")
    if "invalid repetition count" not in err or "{1,256}" not in err or "grep" not in err:
        raise ValueError("stderr does not identify the Android grep failure")
    # Validate every identity field of the incomplete snapshot against prepare.
    # Parse as a process-free snapshot only; it is never a successful capture.
    snapshot="\n".join("CB_ROOT02\tphase\tprepare" if line=="CB_ROOT02\tphase\tcapture" else
        "CB_ROOT02\tresult\tPREPARED" if line=="CB_ROOT02\terror\tNO_APP_PROCESS" else line for line in lines)
    assessor.same_identity(pre,assessor.phase(snapshot,"prepare"))
    archive=pathlib.Path(tempfile.mkdtemp(prefix=stage+".failed-hf01-",dir=kit))
    receipt.rename(archive/receipt.name)
    stderr.rename(archive/stderr.name)
    print("Preserved failed capture files in",archive)

def assess_kit(kit):
    def get(name,optional=False):
        p=kit/name
        if optional and not p.exists():return None
        return assessor.read(p)
    return assessor.assess(get("prepare.tsv"),get("first.tsv"),get("first.log"),get("second.tsv"),get("second.log"),get("redirect.tsv",True),get("redirect.log",True),get("cleanup.tsv",True))
def main():
    p=argparse.ArgumentParser(description=__doc__);p.add_argument("--kit",default=DEFAULT)
    sub=p.add_subparsers(dest="action",required=True)
    i=sub.add_parser("init");i.add_argument("--user",type=int,default=0);i.add_argument("--label-links",action="store_true",help="qualify labels on only the new synthetic links")
    sub.add_parser("prepare")
    c=sub.add_parser("capture");c.add_argument("stage",choices=["first","second","redirect"]);c.add_argument("--log",default=LOG);c.add_argument("--retry-failed",action="store_true",help="preserve and retry only the known Android grep error")
    sub.add_parser("assess");sub.add_parser("cleanup")
    a=p.parse_args()
    try:
        items=payload();kit=pathlib.Path(a.kit).expanduser()
        if a.action=="init":
            if not 0<=a.user<=99999:raise ValueError("Android user out of range")
            kit.mkdir(parents=False,exist_ok=False)
            s={"token":secrets.token_hex(16),"user":a.user,"label_mode":"app-parent-links" if a.label_links else "none"}
            write_new(kit/"session.json",(json.dumps(s)+"\n").encode())
            write_new(kit/"run.pyz",pathlib.Path(sys.argv[0]).read_bytes())
            write_new(kit/"README.md",items["README.md"])
            # This per-session probe is the ONLY normal mod to install. Token
            # auto-runs once per process, avoiding console or config editing.
            b=io.BytesIO()
            with zipfile.ZipFile(b,"w",zipfile.ZIP_DEFLATED) as z:
                for n in ("CinderboxRootProbe02.dll","manifest.json"):z.writestr("CinderboxRootProbe02/"+n,items[n])
                z.writestr("CinderboxRootProbe02/config.json",json.dumps({"Token":s["token"]})+"\n")
            write_new(kit/"CinderboxRootProbe02-1.0.0.zip",b.getvalue())
            print("Kit:",kit,"\nInstall temporary probe ZIP; fully stop Cinderbox; then run prepare.\nToken:",s["token"])
            return 0
        s=state(kit)
        if a.action=="prepare":
            launch_root(kit,"prepare","prepare",s,items)
        elif a.action=="capture":
            pre=assessor.phase(assessor.read(kit/"prepare.tsv"),"prepare")
            if a.stage!="first":
                prior="first" if a.stage=="second" else "second"
                if not (kit/(prior+".tsv")).is_file() or not (kit/(prior+".log")).is_file():raise ValueError("prior capture missing")
            dest=kit/(a.stage+".log")
            data=readlog(a.log,s["token"])
            if a.retry_failed:
                preserve_regex_failure(kit,a.stage,pre)
            if dest.exists() or (kit/(a.stage+".tsv")).exists():raise ValueError("capture already recorded")
            launch_root(kit,a.stage,"capture",s,items)
            cap=assessor.phase(assessor.read(kit/(a.stage+".tsv")),"capture")
            assessor.same_identity(pre,cap);assessor.report(data.decode(),cap)
            write_new(dest,data)
            print("Captured",a.stage)
        elif a.action=="assess":
            result=assess_kit(kit); data=(json.dumps(result,indent=2,sort_keys=True)+"\n").encode()
            # Never overwrite evidence; each assessment is a new file.
            target=kit/("assessment-"+secrets.token_hex(4)+".json")
            write_new(target,data);print(data.decode());print("Saved",target)
        elif a.action=="cleanup":
            pre=assessor.phase(assessor.read(kit/"prepare.tsv"),"prepare")
            # Cleanup can still be requested after a failed app probe; exact initial
            # fingerprint and stopped-process check are required inside root script.
            launch_root(kit,"cleanup","cleanup",s,items,(pre[0]["fixture_sha256"],))
        return 0
    except (ValueError,OSError,TypeError,KeyError,subprocess.TimeoutExpired) as exc:
        print("Stopped safely:",exc,file=sys.stderr);return 2
if __name__=="__main__":sys.exit(main())
