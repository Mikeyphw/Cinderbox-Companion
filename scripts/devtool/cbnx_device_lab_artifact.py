#!/usr/bin/env python3
"""Verify and stage a real-device debug lab APK; no device operations."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

from m16_debug_signing import apk_cert

PACKAGE = "com.sdvsync.cbnxdevice"
LABEL = "Cinderbox Device Lab"


def need(condition, message):
    if not condition:
        raise ValueError(message)


def check_manifest(badging: str, permissions: str, manifest: str):
    need(re.search(r"(?m)^package: name='" + re.escape(PACKAGE) + r"'", badging),
         "DEVICE_LAB_WRONG_PACKAGE")
    need(f"application-label:'{LABEL}'" in badging, "DEVICE_LAB_WRONG_LABEL")
    need("application-debuggable" in badging, "DEVICE_LAB_NOT_DEBUGGABLE")
    need("android.permission.MANAGE_EXTERNAL_STORAGE" in permissions,
         "DEVICE_LAB_ALL_FILES_PERMISSION_MISSING")
    need("rikka.shizuku.ShizukuProvider" in manifest and
         PACKAGE + ".shizuku" in manifest, "DEVICE_LAB_SHIZUKU_PROVIDER_MISSING")
    need(PACKAGE + ".fileprovider" in manifest, "DEVICE_LAB_FILE_PROVIDER_MISSING")


def run(cmd):
    return subprocess.run(cmd, check=True, text=True, capture_output=True,
                          timeout=60).stdout


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk-dir", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--source-sha", required=True)
    parser.add_argument("--aapt", required=True)
    args = parser.parse_args()
    need(re.fullmatch(r"[0-9a-f]{40}", args.source_sha) is not None and
         run(["git", "rev-parse", "HEAD"]).strip() == args.source_sha,
         "DEVICE_LAB_SOURCE_MISMATCH")
    apks = list(args.apk_dir.glob("*.apk"))
    need(len(apks) == 1 and apks[0].is_file() and not apks[0].is_symlink(),
         "DEVICE_LAB_EXPECTED_SINGLE_APK")
    apk = apks[0]
    check_manifest(run([args.aapt, "dump", "badging", str(apk)]),
                   run([args.aapt, "dump", "permissions", str(apk)]),
                   run([args.aapt, "dump", "xmltree", str(apk), "AndroidManifest.xml"]))
    signer = apk_cert(apk)
    need(signer == os.environ.get("CINDERBOX_DEBUG_CERT_SHA256") and
         re.fullmatch(r"[0-9a-f]{64}", signer), "DEVICE_LAB_SIGNER_MISMATCH")
    args.output_dir.mkdir(parents=True, exist_ok=False)
    target = args.output_dir / "Cinderbox-Device-Lab.apk"
    shutil.copyfile(apk, target)
    with target.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    (args.output_dir / "SHA256SUMS").write_text(f"{digest}  {target.name}\n")
    (args.output_dir / "DEVICE_LAB_BUILD.json").write_text(json.dumps({
        "source_commit": args.source_sha,
        "package": PACKAGE,
        "variant": "cbnxDevice",
        "apk": target.name,
        "sha256": digest,
        "debug_certificate_sha256": signer,
        "live_game_paths": True,
        "all_files_manifest_permission": True,
        "shizuku_provider_declared": True,
        "permissions_granted": False,
        "device_qualified": False,
        "release_qualified": False
    }, indent=2) + "\n")
    print("DEVICE_LAB_APK_IDENTITY_PERMISSION_MANIFEST_PASS")


if __name__ == "__main__":
    main()
