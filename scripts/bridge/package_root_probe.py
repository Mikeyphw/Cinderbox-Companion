#!/usr/bin/env python3
"""Compile standalone CB-ROOT01 SMAPI probe, using the existing pinned Android reference."""
import argparse
import pathlib
import subprocess
import tempfile
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
PROJECT = ROOT / "bridge/CinderboxRootProbe"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reference-dir", required=True, type=pathlib.Path)
    parser.add_argument("--output", required=True, type=pathlib.Path)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temp:
        work = pathlib.Path(temp)
        refs = work / "refs"
        refs.mkdir()
        candidates = []
        for archive in sorted(args.reference_dir.glob("*.zip")):
            with zipfile.ZipFile(archive) as z:
                for info in z.infolist():
                    if pathlib.PurePosixPath(info.filename).name == "StardewModdingAPI.dll":
                        if not 1 <= info.file_size <= 32 * 1024 * 1024:
                            raise SystemExit("Invalid SMAPI reference extent")
                        candidates.append(z.read(info))
        if len(candidates) != 1:
            raise SystemExit("Expected exactly one pinned SMAPI reference")
        (refs / "StardewModdingAPI.dll").write_bytes(candidates[0])
        subprocess.run(["dotnet", "run", "--project", str(ROOT / "bridge/CinderboxRootProbe.Tests"), "-c", "Release"], check=True)
        out = work / "out"
        subprocess.run(["dotnet", "build", str(PROJECT / "CinderboxRootProbe.csproj"), "-c", "Release",
                        "-o", str(out), f"-p:SmapiReferenceDir={refs}"], check=True)
        dll = out / "CinderboxRootProbe.dll"
        if not dll.is_file() or dll.read_bytes()[:2] != b"MZ":
            raise SystemExit("Managed probe assembly missing")
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(args.output, "w", zipfile.ZIP_DEFLATED) as z:
            for path in (PROJECT / "manifest.json", PROJECT / "config.json", dll):
                entry = zipfile.ZipInfo("CinderboxRootProbe/" + path.name, (2020, 1, 1, 0, 0, 0))
                z.writestr(entry, path.read_bytes(), compress_type=zipfile.ZIP_DEFLATED)


if __name__ == "__main__":
    main()
