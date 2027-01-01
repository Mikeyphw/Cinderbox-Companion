#!/usr/bin/env python3
"""Strict offline correlation for CB-ROOT02–03; no device or filesystem mutations."""
import json
import re
import pathlib
import argparse
import sys

TOKEN = re.compile(r"[0-9a-f]{32}\Z")
SHA = re.compile(r"[0-9a-f]{64}\Z")
NS = re.compile(r"mnt:\[[0-9]+\]\Z")
CTX = re.compile(r"[A-Za-z0-9_:,.-]{1,256}\Z")
GUID = re.compile(r"[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}\Z")
FIELDS = {"protocol","phase","token","package","user","uid","sdk","selinux","boot","fixture_sha256","result"}
LINKS = ["root-relative","root-absolute","uid-relative","uid-absolute","mods-link"]
LABEL_FIELDS = {"label_mode","parent_context", *("label_"+x for x in LINKS)}
BEFORE_FIELDS = {"before_"+x for x in LINKS}
APP_CONTEXT = re.compile(r"u:object_r:app_data_file:s0(?::c[0-9]+(?:,c[0-9]+)*)?\Z")
FINDINGS = {"direct", *LINKS, *(x+"-identity" for x in LINKS)}
STATUS = {"PASS","MISMATCH","DENIED","MISSING","IO_ERROR","UNAVAILABLE","NOT_LINK_OR_UNAVAILABLE"}
PIN = "d3d336fe-23fc-4443-ac2b-86357d7d7daa"

def need(ok, reason):
    if not ok: raise ValueError(reason)

def phase(data, expected):
    need(len(data) <= 128*1024,"oversized root phase")
    values, apks, procs = {}, [], {}
    for line in data.splitlines():
        if not line.startswith("CB_ROOT02\t"): continue
        parts=line.split("\t"); key=parts[1]; args=parts[2:]
        if key=="error": raise ValueError("root phase incomplete: "+str(args[:1]))
        if key=="apk_sha256":
            need(len(args)==1 and SHA.fullmatch(args[0]) and len(apks)<64,"invalid APK hash")
            apks.append(args[0])
        elif key=="process":
            need(expected=="capture" and len(args)==4 and len(procs)<64,"invalid process sample")
            pid,start,ns,ctx=args
            need(pid.isascii() and pid.isdigit() and int(pid)>0 and start.isascii() and start.isdigit() and NS.fullmatch(ns) and CTX.fullmatch(ctx),"invalid process identity")
            need(int(pid) not in procs,"duplicate process")
            procs[int(pid)] = (start,ns,ctx)
        else:
            need(key in FIELDS|LABEL_FIELDS|BEFORE_FIELDS and key not in values and len(args)==1,"unknown/duplicate phase field")
            values[key]=args[0]
    need(set(values) in (FIELDS, FIELDS|LABEL_FIELDS|(BEFORE_FIELDS if expected=="prepare" else set())) and values["protocol"]=="2" and values["phase"]==expected and values["result"]=={"prepare":"PREPARED","capture":"CAPTURED","cleanup":"CLEANED"}[expected],"incomplete phase")
    need(values["package"]=="com.game.cinderbox" and TOKEN.fullmatch(values["token"]) and SHA.fullmatch(values["fixture_sha256"]) and GUID.fullmatch(values["boot"]) and apks,"invalid root phase")
    if "label_mode" in values:
        label = values["parent_context"]
        need(values["label_mode"]=="app-parent-links" and values["selinux"]=="Enforcing" and APP_CONTEXT.fullmatch(label) and ":c" in label
             and all(values["label_"+x]==label for x in LINKS),"incomplete or mismatched link labeling")
        if expected=="prepare":
            need(all(APP_CONTEXT.fullmatch(values["before_"+x]) for x in LINKS),"invalid previous label")
    for k in ("user","uid","sdk"):
        need(re.fullmatch(r"[0-9]{1,10}",values[k]),"invalid integer "+k)
    need(int(values["uid"])>=10000 and int(values["uid"])//100000==int(values["user"]) and values["selinux"] in {"Enforcing","Permissive","Disabled"},"wrong app identity")
    need(expected!="capture" or procs,"no live app process")
    return values,sorted(apks),procs

def same_identity(pre, cap):
    p,pa,_=pre; c,ca,_=cap
    need(pa==ca and all(p.get(k)==c.get(k) for k in (FIELDS|LABEL_FIELDS)-{"phase","result"}),"APK, device policy, boot, token or fixture identity changed")

def norm(path):
    if not isinstance(path,str) or not path.startswith("/") or len(path)>2048 or any(ord(c)<32 for c in path): return None
    import posixpath
    path=posixpath.normpath(path)
    if path.startswith("/data/data/com.game.cinderbox/"): path=path.replace("/data/data/com.game.cinderbox/","/data/user/0/com.game.cinderbox/",1)
    return path

def report(log, cap):
    v,_,procs=cap
    need(len(log)<=64*1024*1024,"oversized log")
    matches=[]
    for line in log.splitlines():
        if "CB_ROOT02_REPORT " not in line: continue
        raw=line.split("CB_ROOT02_REPORT ",1)[1]
        need(len(raw)<=16384,"oversized report")
        item=json.loads(raw)
        need(type(item) is dict,"malformed report")
        if item.get("token")==v["token"]: matches.append(item)
    need(len(matches)==1,"expected exactly one report for token")
    r=matches[0]
    need(type(r.get("protocol")) is int and r["protocol"]==2 and r.get("version")=="1.0.0","unsupported probe")
    need(type(r.get("pid")) is int and type(r.get("uid")) is int and type(r.get("euid")) is int and r["uid"]==r["euid"]==int(v["uid"]),"wrong managed UID")
    need(procs.get(r["pid"])==(r.get("start"),r.get("mount_namespace"),r.get("selinux_context")),"managed process identity not correlated")
    f=r.get("findings"); need(type(f) is dict and set(f)==FINDINGS and all(isinstance(x,str) and x in STATUS for x in f.values()),"invalid findings")
    p=r.get("paths"); need(type(p) is dict and GUID.fullmatch(str(p.get("smapi_mvid",""))) and isinstance(p.get("smapi_identity"),str) and p["smapi_identity"].startswith("StardewModdingAPI, "),"invalid runtime identity")
    fixture=f"/data/user/{v['user']}/com.game.cinderbox/files/cb-root02-{v['token']}"
    expected=fixture+"/mods"
    actual=norm(p.get("actual_mods_path"))==expected
    loaded=norm(p.get("probe_directory")) in {expected+"/CinderboxRootProbe02",fixture+"/store"}
    for field in ("actual_matches_fixture","probe_from_fixture","redirect_observed","env_override_present","env_matches_fixture","arg_override_present","arg_matches_fixture"):
        need(type(p.get(field)) is bool,"invalid path flag "+field)
    need(p["actual_matches_fixture"]==actual and p["probe_from_fixture"]==loaded and p["redirect_observed"]==(actual and loaded),"path claims not independently corroborated")
    if v.get("label_mode")=="app-parent-links":
        need(r["selinux_context"].split(":",3)[-1]==v["parent_context"].split(":",3)[-1],"process MCS and fixture parent label mismatch")
    return r

def assess(pre, first, first_log, second, second_log, redirect=None, redirect_log=None, cleanup=None):
    p=phase(pre,"prepare"); a=phase(first,"capture"); b=phase(second,"capture")
    for c in (a,b): same_identity(p,c)
    r1=report(first_log,a); r2=report(second_log,b)
    need((r1["pid"],r1["start"])!=(r2["pid"],r2["start"]) and int(r2["start"])>int(r1["start"]),"distinct ordered process restart not proved")
    need(r1["selinux_context"]==r2["selinux_context"] and r1["paths"]["smapi_mvid"]==r2["paths"]["smapi_mvid"] and r1["paths"]["smapi_identity"]==r2["paths"]["smapi_identity"],"runtime identity changed")
    need(r1["paths"]["actual_mods_path"] is not None and r2["paths"]["actual_mods_path"] is not None,"actual Mods root not visible")
    # Both ordinary launches must use the same actual path, neither a redirect.
    need(norm(r1["paths"]["actual_mods_path"])==norm(r2["paths"]["actual_mods_path"]) and not r1["paths"]["actual_matches_fixture"] and not r2["paths"]["actual_matches_fixture"],"ordinary Mods root changed")
    all_reports=[r1,r2]
    def passes(names): return all(all(r["findings"][n]=="PASS" for n in names) for r in all_reports)
    direct=passes(["direct"])
    root=direct and passes(["root-relative","root-absolute","root-relative-identity","root-absolute-identity"])
    uid=direct and passes(["uid-relative","uid-absolute","uid-relative-identity","uid-absolute-identity"])
    link=direct and passes(["mods-link","mods-link-identity"])
    strict=p[0]["selinux"]=="Enforcing"
    result="PRIVATE_ROOT_CREATED_LINKS_RESTART_PROVEN" if root and uid and link and strict else "PRIVATE_UID_LINKS_RESTART_PROVEN" if uid and link and strict else "PRIVATE_LINKS_NOT_QUALIFIED"
    redirected=False; rr=None
    if redirect is not None or redirect_log is not None:
        need(redirect is not None and redirect_log is not None,"incomplete redirect evidence")
        c=phase(redirect,"capture"); same_identity(p,c); rr=report(redirect_log,c)
        need(int(rr["start"])>int(r2["start"]) and rr["paths"]["smapi_mvid"]==r2["paths"]["smapi_mvid"] and rr["paths"]["smapi_identity"]==r2["paths"]["smapi_identity"] and rr["selinux_context"]==r2["selinux_context"],"redirect runtime not a new matching process")
        redirected=bool(strict and uid and link and rr["paths"]["redirect_observed"] and rr["findings"]["mods-link"]=="PASS" and rr["findings"]["mods-link-identity"]=="PASS")
    clean=False
    if cleanup is not None:
        c=phase(cleanup,"cleanup");same_identity(p,c);clean=True
    label_mode=p[0].get("label_mode","none")
    label_evidence=None
    if label_mode=="app-parent-links":
        label_evidence={"parent_context":p[0]["parent_context"],"before":{x:p[0]["before_"+x] for x in LINKS},
            "after":{x:p[0]["label_"+x] for x in LINKS},
            "changed":any(p[0]["before_"+x]!=p[0]["label_"+x] for x in LINKS),
            "verified_across_restarts":True}
    return {"protocol":2,"root02":result,"label_mode":label_mode,"label_evidence":label_evidence,"root_owned_links":root,"root_created_uid_owned_links":uid,"linked_mod_fixture_read":link,
            "restart_proven":True,"selinux":p[0]["selinux"],"apk_sha256":p[1],"fixture_sha256":p[0]["fixture_sha256"],
            "smapi_reference_match":r1["paths"]["smapi_mvid"].lower()==PIN,"first":r1,"second":r2,"redirect":rr,
            "root03":"NATIVE_LINKED_MOD_LOADING_PROVEN" if redirected else "NATIVE_LAUNCH_REDIRECTION_UNPROVEN",
            "native_redirect_proven":redirected,"fixture_cleanup_confirmed":clean,
            "production_storage_admitted":False,"bind_mount_admitted":False}

def read(path,limit=64*1024*1024):
    with pathlib.Path(path).open("rb") as f: data=f.read(limit+1)
    need(len(data)<=limit,"evidence extent exceeded")
    return data.decode("utf-8")

def main():
    a=argparse.ArgumentParser(description=__doc__)
    for name in ("prepare","first","first-log","second","second-log"): a.add_argument("--"+name,required=True)
    for name in ("redirect","redirect-log","cleanup"): a.add_argument("--"+name)
    o=a.parse_args()
    try: result=assess(*(read(getattr(o,k)) for k in ("prepare","first","first_log","second","second_log")),*(read(getattr(o,k)) if getattr(o,k) else None for k in ("redirect","redirect_log","cleanup")))
    except (ValueError,OSError,TypeError,KeyError) as e:
        print(json.dumps({"root02":"INCONCLUSIVE","root03":"INCONCLUSIVE","production_storage_admitted":False,"reason":str(e)}));return 2
    print(json.dumps(result,indent=2,sort_keys=True));return 0
if __name__=="__main__": sys.exit(main())
