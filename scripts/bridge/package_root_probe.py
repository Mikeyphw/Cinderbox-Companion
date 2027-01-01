#!/usr/bin/env python3
"""Compile standalone CB-ROOT01 SMAPI probe, using the existing pinned Android reference."""
import argparse
import pathlib
import subprocess
import tempfile
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reference-dir", required=True, type=pathlib.Path)
    parser.add_argument("--output", required=True, type=pathlib.Path)
    parser.add_argument("--probe", choices=("root01", "root02"), default="root01")
    args = parser.parse_args()
    name = "CinderboxRootProbe" if args.probe == "root01" else "CinderboxPrivateProbe"
    project = ROOT / "bridge" / name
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
        subprocess.run(["dotnet", "run", "--project", str(ROOT / "bridge" / (name + ".Tests")), "-c", "Release"], check=True)
        out = work / "out"
        subprocess.run(["dotnet", "build", str(project / (name + ".csproj")), "-c", "Release",
                        "-o", str(out), f"-p:SmapiReferenceDir={refs}"], check=True)
        dll = out / (name + ".dll")
        if not dll.is_file() or dll.read_bytes()[:2] != b"MZ":
            raise SystemExit("Managed probe assembly missing")
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(args.output, "w", zipfile.ZIP_DEFLATED) as z:
            for path in (project / "manifest.json", project / "config.json", dll):
                entry = zipfile.ZipInfo(name + "/" + path.name, (2020, 1, 1, 0, 0, 0))
                z.writestr(entry, path.read_bytes(), compress_type=zipfile.ZIP_DEFLATED)


if __name__ == "__main__":
    main()
