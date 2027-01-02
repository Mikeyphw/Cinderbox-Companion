#!/usr/bin/env python3
"""Deterministic opt-in KernelSU module; nothing is installed by this builder."""
import argparse
import hashlib
import pathlib
import subprocess
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
FILES = {"module.prop": 0o644, "customize.sh": 0o755, "skip_mount": 0o644, "native-catalog.tsv": 0o644, "bin/cbroot04": 0o755}


def build(output):
    source = ROOT / "root-backend"
    for name in ("customize.sh", "bin/cbroot04"):
        subprocess.run(["sh", "-n", str(source / name)], check=True)
    output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(output, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, mode in sorted(FILES.items()):
            path = source / name
            if not path.is_file() or path.is_symlink():
                raise ValueError(f"Unexpected module input: {name}")
            item = zipfile.ZipInfo(name, (2027, 1, 1, 0, 0, 0))
            item.create_system = 3
            item.external_attr = (0o100000 | mode) << 16
            item.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(item, path.read_bytes())
    with zipfile.ZipFile(output) as archive:
        assert archive.testzip() is None
        assert set(archive.namelist()) == set(FILES)
        for name in FILES:
            assert archive.read(name) == (source / name).read_bytes()
    print(hashlib.sha256(output.read_bytes()).hexdigest(), output)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", required=True, type=pathlib.Path)
    build(parser.parse_args().output)
