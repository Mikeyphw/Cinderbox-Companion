#!/usr/bin/env python3
"""Read-only, operator-driven Firefox userscript admission evidence (not install proof)."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ET
from cbnx06_persistent_debug_signing import EXPECTED_CERT

APP = "com.sdvsync"
BROWSERS = ("io.github.forkmaintainers.iceraven", "org.mozilla.firefox",
            "org.mozilla.firefox_beta", "org.mozilla.fennec_fdroid")
SCRIPT_SHA = "18fba915f7083334daa961a2cc923345a2806ffbdf4e675bb037572eb4fbe706"
PHASES = {"WAITING", "DISPATCHING", "REAUTH_REQUIRED", "REFUSED", "RECORDED", "VERIFY_REQUIRED"}
STATUSES = {"QUEUED", "DOWNLOADING", "VALIDATING", "INSTALLING", "INSTALLED",
            "COMPLETED", "FAILED", "CANCELLED", "DISCARDED", "REVIEW_REQUIRED",
            "BLOCKED", "PAUSED", "INTERRUPTED", "VERIFY_REQUIRED"}
MAX_BYTES = 262144


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def valid_id(value):
    return isinstance(value, str) and re.fullmatch(r"[1-9][0-9]{0,11}", value) is not None


def valid_uuid(value):
    try:
        return str(uuid.UUID(value)) == value
    except (ValueError, TypeError, AttributeError):
        return False


def exact_targets(values):
    pairs = [tuple(v.split(":")) for v in values]
    require(2 <= len(pairs) <= 8 and all(len(p) == 2 and all(map(valid_id, p)) for p in pairs)
            and len(set(pairs)) == len(pairs), "require 2–8 distinct mod:file identities")
    return [list(p) for p in pairs]


def unique_json(pairs):
    result = {}
    for k, v in pairs:
        require(k not in result, "duplicate JSON key")
        result[k] = v
    return result


def parse_prefs(raw, key, limit):
    require(len(raw) <= MAX_BYTES and b"<!DOCTYPE" not in raw.upper()
            and b"<!ENTITY" not in raw.upper(), "unsafe preferences XML")
    root = ET.fromstring(raw)
    matches = [e for e in root if e.attrib.get("name") == key]
    require(root.tag == "map" and len(matches) == 1 and matches[0].tag == "string"
            and len(matches[0]) == 0, "unexpected preferences schema")
    rows = json.loads(matches[0].text or "", object_pairs_hook=unique_json)
    require(isinstance(rows, list) and len(rows) <= limit and
            all(isinstance(row, dict) for row in rows), "unexpected rows")
    return rows


def project(ledger, journal):
    rows = []
    jobs = []
    for row in ledger:
        require(set(row) == {"id", "modId", "fileId", "phase"} and valid_uuid(row["id"])
                and valid_id(row["modId"]) and valid_id(row["fileId"])
                and row["phase"] in PHASES, "invalid ledger row")
        rows.append(dict(row))
    for row in journal:
        require(valid_uuid(row.get("id")) and row.get("status") in STATUSES, "invalid native job")
        # Non-Nexus jobs still count as prior UUIDs, but never publish their metadata.
        nexus = row.get("source") == "nexus"
        if nexus:
            require(valid_id(row.get("modId")) and valid_id(row.get("fileId")), "invalid Nexus job")
        jobs.append({"id": row["id"], "source": "nexus" if nexus else "other",
                     "modId": row["modId"] if nexus else "", "fileId": row["fileId"] if nexus else "",
                     "status": row["status"]})
    require(len({r["id"] for r in rows}) == len(rows) and
            len({(r["modId"], r["fileId"]) for r in rows}) == len(rows) and
            len({r["id"] for r in jobs}) == len(jobs), "duplicate row identity")
    return {"ledger": rows, "jobs": jobs}


def adb(serial, *args):
    result = subprocess.run(["adb", "-s", serial, *args], capture_output=True, timeout=20)
    require(result.returncode == 0 and len(result.stdout) <= MAX_BYTES, "ADB read failed")
    return result.stdout


def snapshot(args):
    require(re.fullmatch(r"[A-Za-z0-9._:-]{1,128}", args.serial), "invalid serial")
    def prop(name):
        return adb(args.serial, "shell", "getprop", name).decode().strip()
    require(prop("ro.kernel.qemu") != "1" and prop("ro.boot.qemu") != "1"
            and not args.serial.startswith("emulator-"), "physical device required")
    require(prop("ro.build.version.sdk") == "36" and prop("ro.product.cpu.abi") == "arm64-v8a",
            "physical API36 ARM64 device required")
    fingerprint = prop("ro.build.fingerprint")
    require(bool(fingerprint), "device fingerprint missing")

    def base_path(package):
        paths = adb(args.serial, "shell", "pm", "path", package).decode().splitlines()
        require(len(paths) == 1 and re.fullmatch(r"package:/[A-Za-z0-9_./=+~-]+/base\.apk", paths[0]),
                "single installed base APK required")
        return paths[0][8:]

    installed = adb(args.serial, "shell", "sha256sum", base_path(APP)).decode().split()
    require(installed and installed[0] == args.apk_sha256, "installed APK hash mismatch")
    # Gecko may be installed as split APKs; record actual version identity, not its contents.
    browser_path = adb(args.serial, "shell", "pm", "path", args.browser)
    require(browser_path.startswith(b"package:"), "browser missing")
    dump = adb(args.serial, "shell", "dumpsys", "package", args.browser)
    version = re.search(rb"(?m)^\s*versionCode=(\d+)\b", dump)
    require(version is not None, "browser version missing")
    def prefs(name, key, limit, optional=False):
        path = "shared_prefs/" + name + ".xml"
        # Fixed shell literals only. Distinguish an absent journal from a failed read.
        if optional:
            command = "'if test -e " + path + "; then cat " + path + "; else echo CBUS04_ABSENT; fi'"
            raw = adb(args.serial, "shell", "run-as", APP, "sh", "-c", command)
            if raw.strip() == b"CBUS04_ABSENT":
                return []
        else:
            raw = adb(args.serial, "shell", "run-as", APP, "cat", path)
        return parse_prefs(raw, key, limit)
    evidence = project(prefs("cbus03_nxm_requests_v1", "rows", 64),
                       prefs("cinderbox_mod_download_journal_v1", "records", 60, True))
    return {"schema": 1, "source": args.source, "apk": args.apk_sha256,
            "device": sha256((args.serial + "\n" + fingerprint).encode()),
            "browser": args.browser, "browserVersion": version.group(1).decode(),
            "script": SCRIPT_SHA, "targets": exact_targets(args.target),
            "captured": int(time.time()), **evidence}


def qualify(before, after):
    for key in ("schema", "source", "apk", "device", "browser", "browserVersion", "script", "targets"):
        require(before.get(key) == after.get(key), "baseline binding mismatch")
    require(before["schema"] == 1 and before["script"] == SCRIPT_SHA, "unknown baseline schema")
    require(0 <= after["captured"] - before["captured"] <= 7200, "stale baseline")
    targets = exact_targets([":".join(x) for x in after["targets"]])
    old_ids = {r["id"] for r in before["ledger"] + before["jobs"]}
    proof = []
    for mod, file in targets:
        candidates = [r for r in after["ledger"] if (r["modId"], r["fileId"]) == (mod, file)]
        require(len(candidates) == 1, "missing exact browser request")
        row = candidates[0]
        require(row["phase"] == "RECORDED" and row["id"] not in old_ids, "request is stale or not recorded")
        matches = [j for j in after["jobs"] if j["id"] == row["id"]]
        require(len(matches) == 1 and matches[0]["source"] == "nexus" and
                (matches[0]["modId"], matches[0]["fileId"]) == (mod, file), "native correlation missing")
        proof.append({"modId": mod, "fileId": file, "jobId": row["id"], "status": matches[0]["status"]})
    return {"status": "NATIVE_ADMISSION_OBSERVED", "source": after["source"], "apk": after["apk"],
            "browser": after["browser"], "browserVersion": after["browserVersion"],
            "script": SCRIPT_SHA, "scriptAndBrowserOperation": "operator-attested",
            "device": after["device"], "proof": proof, "installationQualified": False}


def hosted_artifact(directory, source):
    """Cross-check the retrieved hosted APK and both existing CI attestations."""
    def read_record(name):
        path = directory / name
        require(path.is_file() and not path.is_symlink() and path.stat().st_size <= 65536,
                "missing or unsafe artifact attestation")
        return json.loads(path.read_text(encoding="utf-8"), object_pairs_hook=unique_json)
    apk = directory / "app-debug.apk"
    require(apk.is_file() and not apk.is_symlink() and 0 < apk.stat().st_size <= 1024**3,
            "missing or unsafe debug APK")
    digest = hashlib.sha256()
    with apk.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    actual = digest.hexdigest()
    build = read_record("SOURCE_ATTESTATION.json")
    signer = read_record("SIGNER_ATTESTATION.json")
    require(build.get("schema") == "cbnx06-hosted-debug-apk-v1" and
            signer.get("schema") == "cbnx06-persistent-debug-signer-v1", "wrong artifact schema")
    for record in (build, signer):
        require(record.get("source_sha") == source and record.get("apk_sha256") == actual
                and record.get("release_qualified") is False, "artifact binding mismatch")
    require(all(build.get(flag) is False for flag in (
        "physical_arm64_qualified", "live_firefox_qualified", "live_nexus_qualified")) and
        signer.get("application_id") == APP and signer.get("signing_config") == "ciDebug" and
        signer.get("certificate_sha256") == EXPECTED_CERT and
        signer.get("matches_observed_installed_signer") is True and
        signer.get("installed_apk_bytes_verified_equal") is False and
        signer.get("physical_qualified") is False, "signer or qualification attestation mismatch")
    return actual


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("mode", choices=("before", "after"))
    p.add_argument("--serial", required=True)
    p.add_argument("--source", required=True, help="source SHA from hosted artifact metadata")
    p.add_argument("--apk-sha256", help="SHA-256 of the installed hosted debug APK")
    p.add_argument("--artifact-dir", type=Path, help="extracted certificate-pinned hosted APK and attestations")
    p.add_argument("--browser", choices=BROWSERS, required=True)
    p.add_argument("--target", action="append", required=True, help="mod:file; repeat for 2–8 files")
    p.add_argument("--baseline", type=Path, required=True)
    p.add_argument("--attest-userscript", action="store_true", required=True,
                   help="I use the supplied v2.6.0 script with legacy extension disabled and no manual NXM injection")
    args = p.parse_args()
    try:
        require(re.fullmatch(r"[a-f0-9]{40}", args.source), "invalid source hash")
        if args.artifact_dir is not None:
            digest = hosted_artifact(args.artifact_dir, args.source)
            require(args.apk_sha256 is None or args.apk_sha256 == digest, "explicit APK hash mismatch")
            args.apk_sha256 = digest
        require(args.apk_sha256 is not None and re.fullmatch(r"[a-f0-9]{64}", args.apk_sha256),
                "invalid or missing APK hash")
        current = snapshot(args)
        if args.mode == "before":
            fd = os.open(args.baseline, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
            with os.fdopen(fd, "w") as handle:
                json.dump(current, handle, sort_keys=True)
            print("CBUS04_BASELINE_CAPTURED; perform the browser batch manually")
        else:
            require(args.baseline.stat().st_size <= MAX_BYTES, "baseline too large")
            baseline = json.loads(args.baseline.read_text(), object_pairs_hook=unique_json)
            # Revalidate the sanitized baseline rather than accepting arbitrary evidence.
            require(project(baseline["ledger"], baseline["jobs"]) == {
                "ledger": baseline["ledger"], "jobs": baseline["jobs"]}, "invalid baseline evidence")
            print(json.dumps(qualify(baseline, current), sort_keys=True))
    except (ValueError, KeyError, TypeError, OSError, ET.ParseError, subprocess.SubprocessError):
        # Never print raw provider responses, XML, URLs, or exception data.
        print("CBUS04_REFUSED: missing, inconsistent, stale or unreadable evidence", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
