#!/usr/bin/env python3
"""Build-only tool: use a specific upstream SMAPI release as a compile reference; ship only our mod."""
import argparse
import pathlib
import subprocess
import tempfile
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
PROJECT = ROOT / 'bridge/CinderboxConsoleBridge'


def main():
    parser = argparse.ArgumentParser()
    refs_arg = parser.add_mutually_exclusive_group(required=True)
    refs_arg.add_argument('--reference-zip', type=pathlib.Path)
    refs_arg.add_argument('--reference-dir', type=pathlib.Path)
    parser.add_argument('--output', type=pathlib.Path, required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as work:
        work = pathlib.Path(work)
        refs = work / 'refs'
        refs.mkdir()
        archives = [args.reference_zip] if args.reference_zip else sorted(args.reference_dir.glob('*.zip'))
        candidates = {name: [] for name in ("StardewModdingAPI.dll", "0Harmony.dll")}
        for archive in archives:
            with zipfile.ZipFile(archive) as source:
                for name in source.namelist():
                    filename = pathlib.PurePosixPath(name).name
                    # Thin Harmony uses its sibling runtime dependencies. These
                    # are host-fixture references only, never packaged in the mod.
                    if filename.endswith(".dll") and filename.startswith(("Mono.Cecil", "MonoMod.", "Iced")):
                        candidates.setdefault(filename, [])
                    if filename in candidates:
                        candidates[filename].append(source.read(name))
        for name, matches in candidates.items():
            if len(matches) != 1:
                raise SystemExit(f'Expected exactly one {name} in the pinned release')
            (refs / name).write_bytes(matches[0])
        # Run isolated reflection/transport/Harmony fixtures before packaging.
        # The fixtures do not reference SMAPI or ship inside the bridge archive.
        subprocess.run(['dotnet', 'run', '--project', str(ROOT / 'bridge/CinderboxConsoleBridge.Tests/CinderboxConsoleBridge.Tests.csproj'), '-c', 'Release', f'-p:SmapiReferenceDir={refs}'], check=True)
        out = work / 'build'
        subprocess.run(['dotnet', 'build', str(PROJECT / 'CinderboxConsoleBridge.csproj'), '-c', 'Release', '-o', str(out), f'-p:SmapiReferenceDir={refs}'], check=True)
        dll = out / 'CinderboxConsoleBridge.dll'
        if not dll.is_file() or dll.read_bytes()[:2] != b'MZ':
            raise SystemExit('Bridge build did not produce a managed assembly')
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(args.output, 'w', zipfile.ZIP_DEFLATED) as archive:
            for path in (PROJECT / 'manifest.json', dll):
                info = zipfile.ZipInfo('CinderboxConsoleBridge/' + path.name, date_time=(2020, 1, 1, 0, 0, 0))
                archive.writestr(info, path.read_bytes(), compress_type=zipfile.ZIP_DEFLATED)


if __name__ == '__main__':
    main()
