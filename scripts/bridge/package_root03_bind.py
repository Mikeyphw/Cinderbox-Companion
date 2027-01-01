#!/usr/bin/env python3
"""Build the standalone bind qualification zipapp without a compiler."""
import argparse
import hashlib
import json
import pathlib
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]

def build(output):
    paths = {
        '__main__.py': 'scripts/cb_root03_bind_runner.py',
        'cb_root02_assess.py': 'scripts/cb_root02_assess.py',
        'bind.sh': 'scripts/cb_root03_bind_device.sh',
        'root02.sh': 'scripts/cb_root02_device.sh',
        'README.md': 'docs/roadmap/CB-ROOT03-BIND01.md',
    }
    files = {name: (ROOT / path).read_bytes() for name, path in paths.items()}
    for name in ('__main__.py','cb_root02_assess.py'):
        compile(files[name], name, 'exec')
    files['payload-manifest.json'] = (json.dumps({n: hashlib.sha256(files[n]).hexdigest() for n in ('bind.sh','root02.sh')}, sort_keys=True)+'\n').encode()
    output.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(output, 'w', compression=zipfile.ZIP_DEFLATED) as z:
        for name, data in sorted(files.items()):
            i = zipfile.ZipInfo(name, (2027,1,1,0,0,0))
            i.compress_type = zipfile.ZIP_DEFLATED
            i.external_attr = 0o644 << 16
            z.writestr(i,data)
    with zipfile.ZipFile(output) as z:
        assert z.testzip() is None
        assert all(z.read(n)==b for n,b in files.items())
    print(output, hashlib.sha256(output.read_bytes()).hexdigest())

if __name__ == '__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('--output',type=pathlib.Path,required=True)
    build(p.parse_args().output)
