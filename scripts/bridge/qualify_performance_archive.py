"""Fingerprint a public-reference Cinderbox Performance candidate after managed tests."""
import argparse
import hashlib
import json
import re
import zipfile
from pathlib import Path

def qualify(archive, source_manifest, sha, run, receipt):
    if not re.fullmatch(r"[0-9a-f]{40}", sha) or run <= 0:
        raise ValueError("invalid exact-source qualification identity")
    expected = json.loads(source_manifest.read_text(encoding="utf-8-sig"))
    with zipfile.ZipFile(archive) as z:
        if sorted(z.namelist()) != ["CinderboxPerformance/CinderboxPerformance.dll", "CinderboxPerformance/manifest.json"] or z.testzip() is not None:
            raise ValueError("unexpected archive members or corrupt archive")
        manifest = json.loads(z.read("CinderboxPerformance/manifest.json"))
        if manifest != expected or manifest.get("UniqueID") != "Mikeyphw.CinderboxPerformance" or manifest.get("EntryDll") != "CinderboxPerformance.dll":
            raise ValueError("manifest/source mismatch")
        if not re.fullmatch(r"0\.13\.0-alpha\.[0-9]+", manifest["Version"]) or not z.read("CinderboxPerformance/CinderboxPerformance.dll").startswith(b"MZ"):
            raise ValueError("invalid candidate version/assembly")
    evidence = {"schema": 1, "repository": "Mikeyphw/Cinderbox-Companion", "commit": sha, "version": manifest["Version"],
                "file": archive.name, "sha256": hashlib.sha256(archive.read_bytes()).hexdigest(), "managed_run": run,
                "android_smapi_reference": "Ekyso/SMAPI-For-Cinderbox@4.5.2.5", "native_hook_protocol": 1,
                "private_game_reference_qualified": False, "device_qualified": False}
    receipt.write_text(json.dumps(evidence, indent=2) + "\n", encoding="utf-8")
    return evidence

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--archive", required=True, type=Path)
    parser.add_argument("--manifest", required=True, type=Path)
    parser.add_argument("--commit", required=True)
    parser.add_argument("--run", required=True, type=int)
    parser.add_argument("--receipt", required=True, type=Path)
    a = parser.parse_args()
    try:
        print(json.dumps(qualify(a.archive, a.manifest, a.commit, a.run, a.receipt)))
    except (ValueError, OSError, zipfile.BadZipFile) as ex:
        raise SystemExit(str(ex)) from ex
