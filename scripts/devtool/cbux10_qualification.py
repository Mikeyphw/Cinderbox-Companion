#!/usr/bin/env python3
"""CB-UX10 physical-device evidence packet. No install, app mutation or publish.

A complete packet is ready for human review, not a release authorization.
Build receipt is a CI self-report; cross-check the original Actions run.
"""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys
from datetime import datetime, timezone

from cbux08_evidence import analyze, percentile

REPO = "Mikeyphw/Cinderbox-Companion"
PACKAGE = "com.sdvsync"
TEST_PACKAGE = "com.sdvsync.test"
SHA40 = re.compile(r"[0-9a-f]{40}\Z")
SHA64 = re.compile(r"[0-9a-f]{64}\Z")
TOKEN = re.compile(r"[A-Za-z0-9_-]{1,64}\Z")
PROVIDERS = ("direct", "saf", "root", "shizuku")
SCENARIOS = (
    "migration_preserves_settings_profiles_saves", "warm_cache_external_inventory_reconcile",
    "single_rapid_toggle_dependency_diamond", "folder_nested_tri_state_batch_selection",
    "profile_default_crud_save_binding_a_b_c_manual", "profile_interruption_restart_reconcile",
    "provider_unavailable_readonly_collision_duplicate_wrong_version",
    "game_running_blocks_mutation", "archive_install_update_dependencies_nexus",
    "archive_recovery_cancel_process_death", "backup_restore_import_preimage_recovery",
    "cloud_sync_conflict_stale_choice_account_and_readback", "game_download_repair_rollback_recovery",
    "console_overlay_and_existing_features", "delete_confirmation_is_exact",
    "cinderbox_disabled_format_and_smapi_load",
)
METRICS = {"toggle_visible": 50, "warm_list_visible": 200, "profile_visible": 100, "folder_rename_settle": 300,
           "toggle_settle": None, "profile_settle": None}
COUNTERS = ("full_display", "scoped_display", "strict_inventory", "catalog_inventory",
            "direct_manifest_reads", "direct_manifest_bytes")
FALSE_FLAGS = {"physical_qualification_complete": False, "release_authorized": False,
               "publication_allowed": False, "automatic_install": False}

class Refused(ValueError):
    pass

def require(ok, reason):
    if not ok:
        raise Refused(reason)

def digest(path, limit=512 * 1024 * 1024):
    require(path.is_file() and not path.is_symlink() and 0 < path.stat().st_size <= limit, "unsafe or missing file")
    h = hashlib.sha256()
    with path.open("rb") as f:
        for data in iter(lambda: f.read(1024 * 1024), b""):
            h.update(data)
    return h.hexdigest()

def load(path):
    digest(path, 16 * 1024 * 1024)
    def unique(pairs):
        obj = {}
        for k, v in pairs:
            require(k not in obj, "duplicate JSON key")
            obj[k] = v
        return obj
    obj = json.loads(path.read_text(), object_pairs_hook=unique)
    require(isinstance(obj, dict), "expected JSON object")
    return obj

def save(path, value):
    # Never overwrite evidence or follow an existing symlink.
    with path.open("x", encoding="utf-8") as f:
        json.dump(value, f, sort_keys=True, indent=2, allow_nan=False)
        f.write("\n")

def is_int(n, low=0, high=10**12):
    return type(n) is int and low <= n <= high

def valid_hash(value, pattern=SHA64):
    return isinstance(value, str) and pattern.fullmatch(value) is not None

def flags(doc):
    require(all(doc.get(k) is False for k in FALSE_FLAGS), "unsupported qualification/publication claim")

def receipt(app, test, provenance, source):
    require(valid_hash(source, SHA40), "invalid trusted source commit")
    import m3_build_evidence
    p = m3_build_evidence.verify(app, provenance, source)
    require(app.resolve() != test.resolve(), "app and instrumentation APK must differ")
    m3_build_evidence.inspect_zip(test)
    m3_build_evidence._run([m3_build_evidence._tool("apksigner"), "verify", "--print-certs", str(test)])
    require(m3_build_evidence.certificate_sha256(test) == p["apk"]["signing_certificate_sha256"],
            "instrumentation signer differs from app")
    try:
        badging = m3_build_evidence._run([m3_build_evidence._tool("aapt"), "dump", "badging", str(test)])
    except m3_build_evidence.QualificationError:
        badging = m3_build_evidence._run([m3_build_evidence._tool("aapt2"), "dump", "badging", str(test)])
    package = m3_build_evidence.PACKAGE_FIELD.search(badging)
    require(package is not None and package.group(1) == TEST_PACKAGE, "wrong instrumentation package")
    return {"schema": 1, "kind": "cbux10-debug-kit", "repository": REPO, "source": source,
            "run_id": p["github_run_id"], "app_sha256": digest(app), "test_sha256": digest(test),
            "provenance_sha256": digest(provenance), "signer_sha256": p["apk"]["signing_certificate_sha256"],
            **FALSE_FLAGS}

def validate_kit(kit):
    flags(kit)
    require(kit.get("schema") == 1 and kit.get("kind") == "cbux10-debug-kit" and kit.get("repository") == REPO,
            "wrong kit identity")
    require(valid_hash(kit.get("source"), SHA40) and all(valid_hash(kit.get(k)) for k in
            ("app_sha256", "test_sha256", "provenance_sha256", "signer_sha256")), "invalid kit hashes")
    require(isinstance(kit.get("run_id"), str) and kit["run_id"].isdigit() and int(kit["run_id"]) > 0,
            "invalid CI run")
    require(kit["app_sha256"] != kit["test_sha256"], "duplicate APKs")

def adb(serial, *args):
    proc = subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True, timeout=30)
    require(proc.returncode == 0, "read-only adb query failed")
    return proc.stdout.strip()

def installed_digest(serial, package):
    paths = adb(serial, "shell", "pm", "path", package).splitlines()
    require(len(paths) == 1 and re.fullmatch(r"package:/[A-Za-z0-9_./+=~-]+\.apk", paths[0]),
            "expected one installed APK; split/missing package cannot be compared")
    result = adb(serial, "shell", "sha256sum", paths[0][8:]).split()
    require(len(result) == 2 and valid_hash(result[0]), "installed APK digest unavailable")
    return result[0]

def probe(kit, serial, session):
    validate_kit(kit)
    require(isinstance(serial, str) and re.fullmatch(r"[A-Za-z0-9_.:-]{1,128}", serial)
            and not serial.startswith("emulator-"), "explicit physical-device serial required")
    require(TOKEN.fullmatch(session), "invalid session")
    require(adb(serial, "get-state") == "device", "device not authorized")
    sdk = adb(serial, "shell", "getprop", "ro.build.version.sdk")
    qemu = adb(serial, "shell", "getprop", "ro.kernel.qemu")
    boot_qemu = adb(serial, "shell", "getprop", "ro.boot.qemu")
    require(sdk.isdecimal() and int(sdk) >= 36 and qemu in ("", "0") and boot_qemu in ("", "0"),
            "Android 16+ physical target required")
    app, test = installed_digest(serial, PACKAGE), installed_digest(serial, TEST_PACKAGE)
    require(app == kit["app_sha256"] and test == kit["test_sha256"], "installed APKs do not match CI kit")
    return {"schema": 1, "kind": "cbux10-readonly-probe", "session": session, "source": kit["source"],
            "device_key": hashlib.sha256((session + ":" + serial).encode()).hexdigest(),
            "api": int(sdk), "emulator_indicators": False, "app_sha256": app, "test_sha256": test,
            "utc": datetime.now(timezone.utc).isoformat(), **FALSE_FLAGS}

def check_probe(row, kit, session):
    flags(row)
    require(row.get("schema") == 1 and row.get("kind") == "cbux10-readonly-probe"
            and row.get("session") == session and row.get("source") == kit["source"]
            and row.get("app_sha256") == kit["app_sha256"] and row.get("test_sha256") == kit["test_sha256"]
            and row.get("emulator_indicators") is False and is_int(row.get("api"), 36, 100)
            and valid_hash(row.get("device_key")), "probe not bound to exact Android kit/session")
    timestamp = datetime.fromisoformat(row["utc"])
    require(timestamp.tzinfo is not None, "probe timestamp must include timezone")
    return timestamp

def evidence_file(folder, entry, used):
    require(isinstance(entry, dict) and set(entry) == {"file", "sha256"}, "invalid evidence reference")
    name = entry["file"]
    require(isinstance(name, str) and re.fullmatch(r"[A-Za-z0-9_-][A-Za-z0-9_.-]{0,127}", name)
            and name not in used and valid_hash(entry["sha256"]), "unsafe/reused evidence filename")
    used.add(name)
    path = folder / name
    actual = digest(path)
    require(actual == entry["sha256"] and actual not in used, "evidence digest mismatch or reused bytes")
    used.add(actual)
    return path

def template(kit, session, providers):
    validate_kit(kit)
    require(TOKEN.fullmatch(session) and providers and len(set(providers)) == len(providers)
            and set(providers) <= set(PROVIDERS), "invalid session/providers")
    return {"schema": 1, "session": session, "source": kit["source"], "app_sha256": kit["app_sha256"],
            "test_sha256": kit["test_sha256"], "providers": providers,
            "before_probe": None, "after_probe": None, "prior_apk_sha256": None,
            "operator_attests_real_device_and_disposable_backups": False,
            "scenarios": [{"provider": provider, "scenario": scenario, "result": "pending", "evidence": None}
                          for provider in providers for scenario in SCENARIOS],
            "performance": [], "synthetic": [], **FALSE_FLAGS}

def assess(kit, packet, folder, expected_providers):
    validate_kit(kit)
    flags(packet)
    session = packet.get("session")
    require(isinstance(session, str) and TOKEN.fullmatch(session) and packet.get("schema") == 1 and
            all(packet.get(k) == kit[k] for k in ("source", "app_sha256", "test_sha256")), "packet identity mismatch")
    require(packet.get("operator_attests_real_device_and_disposable_backups") is True, "missing operator attestation")
    require(valid_hash(packet.get("prior_apk_sha256")) and packet["prior_apk_sha256"] != kit["app_sha256"], "migration baseline missing")
    providers = packet.get("providers")
    require(isinstance(providers, list) and providers and len(set(providers)) == len(providers)
            and set(providers) == set(expected_providers) <= set(PROVIDERS), "provider coverage mismatch")
    used = set()
    before = load(evidence_file(folder, packet.get("before_probe"), used))
    after = load(evidence_file(folder, packet.get("after_probe"), used))
    begin, end = check_probe(before, kit, session), check_probe(after, kit, session)
    require(before["device_key"] == after["device_key"] and before["api"] == after["api"] and begin < end,
            "mixed device or non-increasing probe times")
    expected = {(p, s) for p in providers for s in SCENARIOS}
    seen = set()
    for row in packet["scenarios"]:
        key = (row["provider"], row["scenario"])
        require(key in expected and key not in seen and row["result"] == "pass", "missing/failed/duplicate scenario")
        seen.add(key)
        evidence_file(folder, row["evidence"], used)
    require(seen == expected, "incomplete scenario matrix")
    runs, summaries, warnings = set(), [], []
    for ref in packet["performance"]:
        run = load(evidence_file(folder, ref, used))
        key = (run["provider"], run["run_id"])
        require(run["provider"] in providers and isinstance(run["run_id"], str) and TOKEN.fullmatch(run["run_id"])
                and key not in runs and run["session"] == session and run["source"] == kit["source"]
                and run["app_sha256"] == kit["app_sha256"] and run["device_key"] == before["device_key"]
                and is_int(run["mod_count"], 523, 100000), "unbound or duplicate physical run")
        runs.add(key)
        evidence_file(folder, run["trace"], used)
        require(set(run["samples_us"]) == set(METRICS), "physical metric coverage incomplete")
        stats = {}
        for metric, budget in METRICS.items():
            values = run["samples_us"][metric]
            require(isinstance(values, list) and 30 <= len(values) <= 10000 and all(is_int(v, 1) for v in values),
                    "insufficient or invalid physical latency samples")
            stats[metric] = {f"p{p}_ms": percentile(values, p) / 1000 for p in (50, 95, 99)}
            if budget is not None and stats[metric]["p95_ms"] >= budget:
                warnings.append(f"{key[0]}/{key[1]}/{metric}: p95 exceeds {budget}ms")
        require(set(run["warm_toggle_scan_delta"]) == set(COUNTERS) and
                all(type(v) is int and v == 0 for v in run["warm_toggle_scan_delta"].values()), "unexpected warm toggle inventory work")
        require(is_int(run["frames"], 120) and is_int(run["late_frames"], 0, run["frames"])
                and is_int(run["lost_frame_callbacks"]) and run["lost_frame_callbacks"] == 0, "degraded frame evidence")
        require(is_int(run["refresh_hz"], 30, 480) and is_int(run["pss_kib"], 1)
                and is_int(run["peak_pss_kib"], run["pss_kib"]) and is_int(run["read_bytes"]) and is_int(run["write_bytes"])
                and run["thermal"] in ("nominal", "warm", "throttled") and is_int(run["battery_percent"], 0, 100),
                "missing physical performance context")
        if run["late_frames"] * 20 > run["frames"]:
            warnings.append(f"{key[0]}/{key[1]}: investigate >5% late frames")
        if run["thermal"] == "throttled":
            warnings.append(f"{key[0]}/{key[1]}: repeat without thermal throttling")
        summaries.append({"provider": key[0], "run_id": key[1], "mod_count": run["mod_count"], "latency": stats,
                          "frames": run["frames"], "late_frames": run["late_frames"], "refresh_hz": run["refresh_hz"]})
    require(all(sum(p == provider for p, _ in runs) >= 2 for provider in providers), "need two independent physical runs per provider")
    synthetic_ids = set()
    for row in packet["synthetic"]:
        run_id = row["run_id"]
        require(isinstance(run_id, str) and TOKEN.fullmatch(run_id) and run_id not in synthetic_ids, "duplicate synthetic run")
        synthetic_ids.add(run_id)
        path = evidence_file(folder, row["raw"], used)
        require(path.stat().st_size <= 16 * 1024 * 1024, "oversized synthetic evidence")
        report = analyze(path.read_text(), run_id)
        warnings.extend(f"synthetic/{run_id}: {flag}" for flag in report["investigate"])
    require(len(synthetic_ids) >= 2, "need two independent UX08 raw synthetic runs")
    return {"schema": 1, "kind": "cbux10-review-packet", "source": kit["source"], "session": session,
            "result": "REVIEW_REQUIRED" if not warnings else "INVESTIGATION_REQUIRED",
            "scenario_count": len(seen), "physical_runs": summaries, "synthetic_runs": len(synthetic_ids),
            "investigate": warnings, "operator_evidence_not_independently_authenticated": True, **FALSE_FLAGS}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("prepare")
    for name in ("app", "test", "provenance", "output"): p.add_argument("--" + name, type=Path, required=True)
    p.add_argument("--source", required=True)
    for command in ("probe", "template", "assess"):
        p = sub.add_parser(command)
        p.add_argument("--kit", type=Path, required=True)
        p.add_argument("--output", type=Path, required=True)
        if command in ("probe", "template"): p.add_argument("--session", required=True)
        if command == "probe": p.add_argument("--serial", required=True)
        if command != "probe": p.add_argument("--providers", nargs="+", choices=PROVIDERS, required=True)
        if command == "assess":
            p.add_argument("--packet", type=Path, required=True)
            p.add_argument("--evidence-dir", type=Path, required=True)
    a = parser.parse_args()
    try:
        if a.command == "prepare": result = receipt(a.app, a.test, a.provenance, a.source)
        else:
            kit = load(a.kit)
            if a.command == "probe": result = probe(kit, a.serial, a.session)
            elif a.command == "template": result = template(kit, a.session, a.providers)
            else: result = assess(kit, load(a.packet), a.evidence_dir, a.providers)
        save(a.output, result)
        return 0
    except (ValueError, OSError, KeyError, TypeError, AttributeError, subprocess.TimeoutExpired) as exc:
        print("CBUX10_REFUSED:", str(exc), file=sys.stderr)
        return 2

if __name__ == "__main__":
    sys.exit(main())
