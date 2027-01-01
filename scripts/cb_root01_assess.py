#!/usr/bin/env python3
"""Offline CB-ROOT01 evidence correlation. No shell, device access, or mount writes."""
import argparse
import json
import pathlib
import re
import sys

TOKEN = re.compile(r"[0-9a-f]{32}\Z")
SHA = re.compile(r"[0-9a-f]{64}\Z")
NS = re.compile(r"mnt:\[[0-9]+\]\Z")
CONTEXT = re.compile(r"[A-Za-z0-9_:,.-]{1,256}\Z")
MOUNT = re.compile(r"(?:unknown|[0-9]+,[0-9]+:[0-9]+,[A-Za-z0-9_.-]+)\Z")
REPORT = "CB_ROOT01_REPORT "
MAX_LOG = 64 * 1024 * 1024
FINDINGS = {"direct", "relative", "absolute", "relative_link", "absolute_link"}
STATUS = {"PASS", "MISMATCH", "DENIED", "MISSING", "IO_ERROR", "UNAVAILABLE", "NOT_LINK_OR_UNAVAILABLE"}
SINGLE = {"protocol", "phase", "token", "package", "user", "uid", "sdk", "selinux", "root_namespace",
          "candidate_mount", "root_symlink", "isolated_bind", "isolated_bind_detail", "result"}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def parse_phase(text, phase):
    require(len(text) <= 128 * 1024, "Root evidence exceeds budget")
    values, apks, processes = {}, [], {}
    for line in text.splitlines():
        if not line.startswith("CB_ROOT01\t"):
            continue
        fields = line.split("\t")
        key, args = fields[1], fields[2:]
        if key == "error":
            raise ValueError("Device reported an incomplete phase")
        if key == "apk_sha256":
            require(len(args) == 1 and SHA.fullmatch(args[0]) and len(apks) < 64, "Invalid APK digest")
            apks.append(args[0])
        elif key == "process":
            require(len(args) in (7, 8) and len(processes) < 64, "Malformed process sample")
            pid, start, ns, context, candidate, mods, view = args[:7]
            detail = args[7] if len(args) == 8 else "UNREPORTED"
            require(detail in {"UNREPORTED", "PASS", "NO_NSENTER", "NAMESPACE_READ_FAILED", "NSENTER_OR_CHILD_FAILED"}, "Invalid namespace diagnostic")
            require(pid.isascii() and pid.isdigit() and int(pid) > 0 and start.isascii() and start.isdigit()
                    and NS.fullmatch(ns) and CONTEXT.fullmatch(context)
                    and MOUNT.fullmatch(candidate) and MOUNT.fullmatch(mods)
                    and view in {"PASS", "FAIL_OR_UNAVAILABLE", "UNAVAILABLE"}, "Invalid process identity")
            require(int(pid) not in processes, "Duplicate process sample")
            processes[int(pid)] = {"start": start, "mount_namespace": ns, "selinux_context": context,
                                   "candidate_mount": candidate, "mods_mount": mods, "root_namespace_read": view, "root_namespace_detail": detail}
        else:
            require(key in SINGLE and len(args) == 1 and key not in values, "Duplicate or unknown root field")
            values[key] = args[0]
    require(values.get("protocol") == "1" and values.get("phase") == phase
            and TOKEN.fullmatch(values.get("token", "")), "Wrong protocol, phase or token")
    expected = {"prepare": "PREPARED", "capture": "CAPTURED", "cleanup": "CLEANED"}[phase]
    require(values.get("result") == expected, "Phase did not complete")
    if phase != "cleanup":
        require(values.get("package") == "com.game.cinderbox", "Unexpected package")
        for key in ("user", "uid", "sdk"):
            require(re.fullmatch(r"[0-9]{1,10}", values.get(key, "")), f"Invalid {key}")
        require(int(values["uid"]) >= 10000 and apks and NS.fullmatch(values.get("root_namespace", ""))
                and values.get("selinux") in {"Enforcing", "Permissive", "Disabled", "Unknown"}, "Invalid package/root context")
    if phase == "prepare":
        require(values.get("root_symlink") == "PASS" and values.get("isolated_bind") in {"PASS", "FAIL_OR_UNAVAILABLE", "UNAVAILABLE"}
                and MOUNT.fullmatch(values.get("candidate_mount", "")), "Missing fixture results")
    if phase == "prepare" and "isolated_bind_detail" in values:
        require(values["isolated_bind_detail"] in {"PASS", "NO_UNSHARE", "NAMESPACE_ID_FAILED", "NAMESPACE_NOT_ISOLATED", "PRIVATE_PROPAGATION_FAILED", "BIND_FAILED", "BIND_READ_FAILED", "UNMOUNT_FAILED", "DETACHED_VIEW_NOT_EMPTY", "UNSHARE_OR_CHILD_FAILED"}, "Invalid bind diagnostic")
    if phase == "capture":
        require(processes, "No package process samples")
    return values, sorted(apks), processes


def parse_report(log, token):
    require(len(log) <= MAX_LOG, "SMAPI log exceeds budget; supply the exact CB_ROOT01_REPORT line")
    matches = []
    for line in log.splitlines():
        if REPORT not in line:
            continue
        raw = line.split(REPORT, 1)[1]
        require(len(raw) <= 8192, "Oversized managed report")
        try:
            item = json.loads(raw)
        except json.JSONDecodeError as exc:
            raise ValueError("Malformed managed report") from exc
        require(isinstance(item, dict), "Malformed managed report")
        if item.get("token") == token:
            matches.append(item)
    require(len(matches) == 1, "Expected exactly one managed report for this token")
    report = matches[0]
    require(type(report.get("protocol")) is int and report.get("protocol") == 1 and report.get("version") == "1.0.0", "Unsupported managed probe")
    require(type(report.get("pid")) is int and report["pid"] > 0, "Invalid managed PID")
    findings = report.get("findings")
    require(isinstance(findings, dict) and set(findings) == FINDINGS
            and all(isinstance(v, str) and v in STATUS for v in findings.values()), "Invalid managed findings")
    scratch = report.get("app_cache_scratch")
    require(isinstance(scratch, dict) and set(scratch) == {"status", "cleaned"} and
            isinstance(scratch["status"], str) and scratch["status"] in STATUS and type(scratch["cleaned"]) is bool,
            "Invalid private cache probe")
    return report


def assess(prepare, capture, log, cleanup=None):
    pre, pre_apks, _ = parse_phase(prepare, "prepare")
    cap, cap_apks, processes = parse_phase(capture, "capture")
    require(all(pre[key] == cap[key] for key in ("token", "package", "user", "uid", "sdk", "selinux"))
            and pre_apks == cap_apks, "Package identity, token or device policy changed between phases")
    report = parse_report(log, pre["token"])
    uid = int(cap["uid"])
    require(type(report.get("uid")) is int and type(report.get("euid")) is int
            and report["uid"] == uid and report["euid"] == uid, "Not the installed package UID")
    proc = processes.get(report["pid"])
    require(proc is not None and all(report.get(key) == proc[key] for key in ("start", "mount_namespace", "selinux_context")),
            "Managed process identity, start time, namespace or SELinux context could not be correlated")
    cleaned = False
    if cleanup is not None:
        final, _, _ = parse_phase(cleanup, "cleanup")
        require(final["token"] == pre["token"], "Cleanup token differs")
        cleaned = True
    findings = report["findings"]
    traversal = all(findings[key] == "PASS" for key in ("direct", "relative", "absolute"))
    link_identity = all(findings[key] == "PASS" for key in ("relative_link", "absolute_link"))
    scratch = report["app_cache_scratch"]
    if findings["direct"] != "PASS":
        outcome = "APP_CANDIDATE_NOT_ACCESSIBLE"
        recommendation = ("Private cache POSIX capability passed. Investigate a durable app-owned location for CB-ROOT02; never deploy into cache."
                          if scratch["status"] == "PASS" and scratch["cleaned"] else
                          "Investigate an app-context-accessible POSIX candidate; do not relax SELinux or install a bind module.")
    elif not traversal:
        outcome = "APP_SYMLINK_TRAVERSAL_NOT_PROVEN"
        recommendation = ("Private cache POSIX capability passed; qualify persistent app-private paths separately."
                          if scratch["status"] == "PASS" and scratch["cleaned"] else
                          "Investigate the individual relative/absolute failures before choosing a storage backend.")
    elif not link_identity:
        outcome = "APP_TRAVERSAL_PROVEN_LINK_IDENTITY_UNCONFIRMED"
        recommendation = "Verify link identity with the real runtime before deploying."
    else:
        outcome = "APP_POSIX_READ_AND_LINK_TRAVERSAL_PROVEN"
        recommendation = ("Proceed to an explicitly isolated CB-ROOT02 experiment; app-context bind visibility is still unproven."
                          if pre["isolated_bind"] == "PASS" and proc["root_namespace_read"] == "PASS" and cap["selinux"] == "Enforcing"
                          else "Resolve isolated bind/namespace visibility or SELinux qualification before CB-ROOT02.")
    return {
        "protocol": 1,
        "package": cap["package"], "apk_sha256": cap_apks, "sdk": int(cap["sdk"]),
        "selinux": cap["selinux"], "process": {"pid": report["pid"], "uid": uid, **proc},
        "isolated_root_bind": pre["isolated_bind"], "isolated_root_bind_detail": pre.get("isolated_bind_detail", "UNREPORTED"), "managed_findings": findings,
        "app_cache_scratch": scratch,
        "outcome": outcome, "fixture_cleanup_confirmed": cleaned,
        "app_context_bind_mount_proven": False, "production_mount_admitted": False,
        "recommendation": recommendation
    }


def read_bounded(path, max_bytes):
    with pathlib.Path(path).open("rb") as stream:
        payload = stream.read(max_bytes + 1)
    require(len(payload) <= max_bytes, "Evidence file exceeds budget")
    return payload.decode("utf-8", errors="replace")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--prepare", required=True)
    parser.add_argument("--capture", required=True)
    parser.add_argument("--log", required=True)
    parser.add_argument("--cleanup")
    args = parser.parse_args()
    try:
        result = assess(read_bounded(args.prepare, 128 * 1024), read_bounded(args.capture, 128 * 1024),
                        read_bounded(args.log, MAX_LOG),
                        read_bounded(args.cleanup, 128 * 1024) if args.cleanup else None)
    except (ValueError, OSError) as exc:
        print(json.dumps({"outcome": "INCONCLUSIVE", "production_mount_admitted": False, "reason": str(exc)}))
        return 2
    print(json.dumps(result, indent=2, sort_keys=True))
    return 0


if __name__ == "__main__":
    sys.exit(main())
