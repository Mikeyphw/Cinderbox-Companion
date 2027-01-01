#!/usr/bin/env python3
"""Offline identity, ownership, label and restart correlation for CB-ROOT02."""
import argparse
import json
import re
import sys
from cb_root01_assess import require, TOKEN, SHA, NS, CONTEXT, STATUS, read_bounded

APP = {"app_marker", "app_relative", "app_absolute"}
ROOT = {"root_marker", "root_relative", "root_absolute"}
FINDINGS = {"direct", "relative", "absolute", "relative_link", "absolute_link", "root_marker"}
IDENTITY = {"protocol", "phase", "token", "package", "user", "uid", "sdk", "selinux", "root_namespace", "result"}
PHASES = {"capture-create": "CAPTURED", "stage": "STAGED", "capture-verify": "CAPTURED", "cleanup": "CLEANED"}


def parse_phase(text, phase):
    values, apks, processes, meta = {}, [], {}, {}
    for line in text.splitlines():
        fields = line.split("\t")
        if fields[0] != "CB_ROOT02":
            continue
        require(len(fields) >= 3, "Malformed root evidence")
        key, args = fields[1], fields[2:]
        if key == "apk_sha256":
            require(len(args) == 1 and SHA.fullmatch(args[0]) and len(apks) < 64, "Invalid APK digest")
            apks.append(args[0])
        elif key == "process":
            require(len(args) == 4 and len(processes) < 64, "Invalid process")
            pid, start, ns, ctx = args
            require(pid.isascii() and pid.isdigit() and int(pid) > 0 and start.isascii() and start.isdigit()
                    and NS.fullmatch(ns) and CONTEXT.fullmatch(ctx) and int(pid) not in processes, "Invalid process identity")
            processes[int(pid)] = {"start": start, "mount_namespace": ns, "selinux_context": ctx}
        elif key == "meta":
            require(len(args) == 3, "Invalid metadata")
            name, ids, label = args
            require(name in APP | ROOT and name not in meta and re.fullmatch(r"[0-9]+:[0-9]+", ids)
                    and (label == "UNAVAILABLE" or (CONTEXT.fullmatch(label) and ":object_r:" in label)), "Invalid ownership or label")
            meta[name] = (ids, label)
        else:
            require(key in IDENTITY and len(args) == 1 and key not in values, "Unknown/incomplete root evidence")
            values[key] = args[0]
    require(set(values) == IDENTITY and values["protocol"] == "2" and values["phase"] == phase
            and values["result"] == PHASES[phase] and TOKEN.fullmatch(values["token"])
            and values["package"] == "com.game.cinderbox" and NS.fullmatch(values["root_namespace"])
            and values["selinux"] in {"Enforcing", "Permissive", "Disabled"} and apks, "Incomplete root identity")
    require(all(re.fullmatch(r"[0-9]{1,10}", values[k]) for k in ("user", "uid", "sdk"))
            and int(values["uid"]) >= 10000 and int(values["uid"]) // 100000 == int(values["user"]), "Invalid package UID")
    require(set(meta) == (APP if phase == "capture-create" else set() if phase == "cleanup" else APP | ROOT), "Missing metadata")
    require(bool(processes) == phase.startswith("capture"), "Missing or unexpected live process")
    return values, sorted(apks), processes, meta


def parse_report(text, token, phase, proc, uid):
    matches = []
    for line in text.splitlines():
        if "CB_ROOT02_REPORT " not in line:
            continue
        raw = line.split("CB_ROOT02_REPORT ", 1)[1]
        require(len(raw) < 8192, "Oversized report")
        value = json.loads(raw)
        require(isinstance(value, dict), "Invalid managed report")
        if value.get("token") == token and value.get("phase") == phase:
            matches.append(value)
    require(len(matches) == 1, "Expected exactly one report for challenge and phase")
    report = matches[0]
    require(report.get("protocol") == 2 and report.get("version") == "1.0.0", "Unsupported probe")
    identity = report.get("identity")
    require(isinstance(identity, dict) and type(identity.get("pid")) is int and type(identity.get("uid")) is int
            and type(identity.get("euid")) is int and identity["uid"] == uid == identity["euid"], "Wrong managed UID")
    sample = proc.get(identity["pid"])
    require(sample is not None and all(identity.get(k) == v for k, v in sample.items()), "Uncorrelated managed process")
    result = report.get("result")
    require(isinstance(result, dict) and result.get("status") == "MEASURED", "Incomplete managed measurement")
    for name in ("app", "root"):
        data = result.get(name)
        if phase == "create" and name == "root":
            require(data is None, "Unexpected root test")
            continue
        require(isinstance(data, dict) and set(data) == FINDINGS and all(isinstance(v, str) and v in STATUS | {"NOT_TESTED"} for v in data.values()), "Invalid findings")
        require(data["root_marker"] == "NOT_TESTED" if name == "app" else data["root_marker"] != "NOT_TESTED", "Wrong marker test")
    return identity, result


def assess(create, stage, verify, cleanup, create_log, verify_log):
    c, s, v, x = [parse_phase(t, p) for t, p in zip((create, stage, verify, cleanup), PHASES)]
    base, hashes, _, _ = c
    for fields, apks, _, _ in (s, v, x):
        require(all(fields[k] == base[k] for k in ("token", "package", "user", "uid", "sdk", "selinux"))
                and apks == hashes, "Package or policy changed")
    uid = int(base["uid"])
    a, ar = parse_report(create_log, base["token"], "create", c[2], uid)
    b, br = parse_report(verify_log, base["token"], "verify", v[2], uid)
    require((a["pid"], a["start"]) != (b["pid"], b["start"]), "No process restart proven")
    app_ok = all(value == "PASS" for r in (ar, br) for k, value in r["app"].items() if k != "root_marker")
    root_ok = all(value == "PASS" for value in br["root"].values())
    meta_stable = all(c[3][k] == s[3][k] == v[3][k] for k in APP) and s[3] == v[3]
    ownership_labels = all(s[3]["app_" + k] == s[3]["root_" + k] and s[3]["root_" + k][0].split(":")[0] == str(uid)
                           and s[3]["root_" + k][1] != "UNAVAILABLE" for k in ("marker", "relative", "absolute"))
    admitted = app_ok and root_ok and meta_stable and ownership_labels and base["selinux"] == "Enforcing"
    outcome = ("PRIVATE_ROOT_MANAGED_SYMLINKS_PROVEN" if admitted else
               "PRIVATE_APP_SYMLINKS_PROVEN_ROOT_NOT_QUALIFIED" if app_ok else "PRIVATE_APP_SYMLINKS_NOT_PROVEN")
    return {"outcome": outcome, "package": base["package"], "apk_sha256": hashes, "sdk": int(base["sdk"]),
            "selinux": base["selinux"], "uid": uid, "create": ar, "verify": br,
            "process_restart_proven": True, "ownership_labels_match": ownership_labels, "metadata_stable": meta_stable,
            "fixture_cleanup_confirmed": True, "private_root_managed_fixture_qualified": admitted,
            "production_mount_admitted": False, "smapi_mods_redirection_proven": False,
            "metadata": s[3], "recommendation": "Qualify SMAPI Mods redirection separately; never deploy into cache."}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for flag in ("create", "stage", "verify", "cleanup", "create-log", "verify-log"):
        p.add_argument("--" + flag, required=True)
    args = p.parse_args()
    try:
        result = assess(*(read_bounded(getattr(args, name), 128 * 1024) for name in ("create", "stage", "verify", "cleanup", "create_log", "verify_log")))
    except (ValueError, OSError, KeyError, TypeError) as exc:
        print(json.dumps({"outcome": "INCONCLUSIVE", "production_mount_admitted": False, "reason": str(exc)}))
        return 2
    print(json.dumps(result, indent=2, sort_keys=True))
    return 0

if __name__ == "__main__":
    sys.exit(main())
