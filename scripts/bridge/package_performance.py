#!/usr/bin/env python3
"""Build-only tool: use a specific upstream SMAPI release as a compile reference; ship only our mod."""
import argparse
import hashlib
import pathlib
import subprocess
import tempfile
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
PROJECT = ROOT / 'bridge/CinderboxPerformance'


ANDROID_REFS = ('StardewModdingAPI.dll', 'SMAPI.Toolkit.CoreInterfaces.dll', 'SMAPI.Toolkit.dll', 'Newtonsoft.Json.dll', '0Harmony.dll')
# Compile-only files from Mikeyphw/StardewBuildReferences, commit 36596b49b5b930882cb6c020358a4e151d238ad1.
GAME_REFS = {
    'Stardew Valley.dll': '7f1e5b8e58d2758b78570ba771bbeb03d33522f62188bf6c32edf0cf626deaee',
    'StardewValley.GameData.dll': '9c03497c2d2ac24c94e2f25b3c2fc39ecde1bc97341e514c5f9fdcc1e759cb81',
    'MonoGame.Framework.dll': '540991db74140f52f5404d516546f3e0abd84037765255a055d9cf3aede767ea',
}


def collect_android_references(archives, refs):
    candidates = {name: [] for name in ANDROID_REFS}
    for archive in archives:
        with zipfile.ZipFile(archive) as source:
            for member in source.infolist():
                name = pathlib.PurePosixPath(member.filename).name
                if name in candidates and not member.is_dir():
                    candidates[name].append(source.read(member))
    for name, matches in candidates.items():
        if len(matches) != 1 or not matches[0].startswith(b'MZ'):
            raise SystemExit(f'Expected exactly one valid {name} in pinned Android SMAPI release; found {len(matches)}')
    for name, matches in candidates.items():
        (refs / name).write_bytes(matches[0])


def collect_game_references(root, destination):
    # No desktop SMAPI or broad directory copy. Validate exact operator-supplied bytes.
    source = root / 'linux-x64' / 'game'
    for name, expected in GAME_REFS.items():
        path = source / name
        if not path.is_file():
            raise SystemExit(f'Missing pinned game reference: {name}')
        data = path.read_bytes()
        if hashlib.sha256(data).hexdigest() != expected:
            raise SystemExit(f'Unexpected SHA-256 for pinned game reference: {name}')
        (destination / name).write_bytes(data)


def main():
    parser = argparse.ArgumentParser()
    refs_arg = parser.add_mutually_exclusive_group(required=True)
    refs_arg.add_argument('--reference-zip', type=pathlib.Path)
    refs_arg.add_argument('--reference-dir', type=pathlib.Path)
    parser.add_argument('--game-reference-root', type=pathlib.Path, help='Optional authorized checkout of private StardewBuildReferences (pinned hashes)')
    parser.add_argument('--output', type=pathlib.Path, required=True)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as work:
        work = pathlib.Path(work)
        refs = work / 'refs'
        refs.mkdir()
        archives = [args.reference_zip] if args.reference_zip else sorted(args.reference_dir.glob('*.zip'))
        collect_android_references(archives, refs)
        build_args = [f'-p:SmapiReferenceDir={refs}']
        if args.game_reference_root:
            game = work / 'game'
            game.mkdir()
            collect_game_references(args.game_reference_root, game)
            build_args.append(f'-p:GameReferenceDir={game}')
        out = work / 'build'
        subprocess.run(['dotnet', 'build', str(PROJECT / 'CinderboxPerformance.csproj'), '-c', 'Release', '-o', str(out), *build_args], check=True)
        subprocess.run(['dotnet', 'run', '--project', str(ROOT / 'bridge/CinderboxPerformance.CPTests'), '-c', 'Release', f'-p:SmapiReferenceDir={refs}'], check=True)
        dll = out / 'CinderboxPerformance.dll'
        if not dll.is_file() or dll.read_bytes()[:2] != b'MZ':
            raise SystemExit('Performance build did not produce a managed assembly')
        args.output.parent.mkdir(parents=True, exist_ok=True)
        with zipfile.ZipFile(args.output, 'w', zipfile.ZIP_DEFLATED) as archive:
            for path in (PROJECT / 'manifest.json', dll):
                info = zipfile.ZipInfo('CinderboxPerformance/' + path.name, date_time=(2020, 1, 1, 0, 0, 0))
                archive.writestr(info, path.read_bytes(), compress_type=zipfile.ZIP_DEFLATED)


if __name__ == '__main__':
    main()
