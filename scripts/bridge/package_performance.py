#!/usr/bin/env python3
"""Build-only tool: use a specific upstream SMAPI release as a compile reference; ship only our mod."""
import argparse
import hashlib
import pathlib
import subprocess
import struct
import uuid
import tempfile
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
PROJECT = ROOT / 'bridge/CinderboxPerformance'


ANDROID_REFS = ('StardewModdingAPI.dll', 'SMAPI.Toolkit.CoreInterfaces.dll', 'SMAPI.Toolkit.dll', 'Newtonsoft.Json.dll', '0Harmony.dll')
# Standalone Harmony execution needs its managed dependencies in addition to the
# compile references. Extract only recognized names from the same pinned release;
# these are test inputs and never enter the distributed archive.
HARMONY_TEST_REFS = (
    'Mono.Cecil.dll', 'Mono.Cecil.Rocks.dll', 'Mono.Cecil.Mdb.dll', 'Mono.Cecil.Pdb.dll',
    'MonoMod.Core.dll', 'MonoMod.Utils.dll', 'MonoMod.RuntimeDetour.dll',
    'MonoMod.Backports.dll', 'MonoMod.ILHelpers.dll', 'MonoMod.Common.dll',
    'MonoMod.Iced.dll', 'Iced.dll',
)
# Compile-only files from Mikeyphw/StardewBuildReferences, commit 36596b49b5b930882cb6c020358a4e151d238ad1.
GAME_REFS = {
    'Stardew Valley.dll': '7f1e5b8e58d2758b78570ba771bbeb03d33522f62188bf6c32edf0cf626deaee',
    'StardewValley.GameData.dll': '9c03497c2d2ac24c94e2f25b3c2fc39ecde1bc97341e514c5f9fdcc1e759cb81',
    'MonoGame.Framework.dll': '540991db74140f52f5404d516546f3e0abd84037765255a055d9cf3aede767ea',
}


def managed_mvid(path):
    """Read the Module table's MVID from CLI metadata; fail on malformed references."""
    b = path.read_bytes()
    def u16(o): return struct.unpack_from('<H', b, o)[0]
    def u32(o): return struct.unpack_from('<I', b, o)[0]
    def u64(o): return struct.unpack_from('<Q', b, o)[0]
    try:
        pe = u32(0x3c)
        if b[:2] != b'MZ' or b[pe:pe+4] != b'PE\0\0':
            raise ValueError('PE signature')
        opt = pe + 24
        magic = u16(opt)
        if magic not in (0x10b, 0x20b):
            raise ValueError('optional header')
        directories = opt + (112 if magic == 0x20b else 96)
        sections = opt + u16(pe + 20)
        def offset(rva):
            for i in range(u16(pe + 6)):
                sec = sections + i * 40
                va, size, raw = u32(sec+12), u32(sec+16), u32(sec+20)
                if va <= rva < va + size:
                    return raw + rva - va
            raise ValueError('unmapped RVA')
        cli = offset(u32(directories + 14 * 8))
        md = offset(u32(cli + 8))
        if b[md:md+4] != b'BSJB':
            raise ValueError('CLI metadata signature')
        pos = md + ((16 + u32(md + 12) + 3) & ~3)
        streams = {}
        count = u16(pos + 2)
        pos += 4
        for _ in range(count):
            off, size = u32(pos), u32(pos + 4)
            name_end = b.index(0, pos + 8, pos + 40)
            name = b[pos + 8:name_end].decode('ascii')
            streams[name] = (md + off, size)
            pos = md + ((name_end + 1 - md + 3) & ~3)
        table, table_size = streams.get('#~') or streams['#-']
        guid, guid_size = streams['#GUID']
        heaps = b[table + 6]
        valid = u64(table + 8)
        if not valid & 1 or u32(table + 24) != 1:
            raise ValueError('Module table row count')
        row = table + 24 + 4 * valid.bit_count()
        index = row + 2 + (4 if heaps & 1 else 2)
        mvid = u32(index) if heaps & 2 else u16(index)
        if mvid < 1 or mvid * 16 > guid_size:
            raise ValueError('MVID index')
        return str(uuid.UUID(bytes_le=b[guid+(mvid-1)*16:guid+mvid*16]))
    except (ValueError, KeyError, IndexError, struct.error) as ex:
        raise SystemExit(f'Cannot bind Android SMAPI MVID: {ex}') from ex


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


def collect_harmony_test_references(archives, refs):
    candidates = {name: [] for name in HARMONY_TEST_REFS}
    for archive in archives:
        with zipfile.ZipFile(archive) as source:
            for member in source.infolist():
                name = pathlib.PurePosixPath(member.filename).name
                if name in candidates and not member.is_dir():
                    candidates[name].append(source.read(member))
    for name, matches in candidates.items():
        if not matches:
            continue
        if len(matches) != 1 or not matches[0].startswith(b'MZ'):
            raise SystemExit(f'Expected one valid Harmony test dependency {name}; found {len(matches)}')
        (refs / name).write_bytes(matches[0])
    if not (refs / 'Mono.Cecil.dll').is_file():
        raise SystemExit('Pinned Android SMAPI release lacks Mono.Cecil.dll for Harmony execution testing')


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
        collect_harmony_test_references(archives, refs)
        build_args = [f'-p:SmapiReferenceDir={refs}', f"-p:CinderboxSmapiMvid={managed_mvid(refs / 'StardewModdingAPI.dll')}"]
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
