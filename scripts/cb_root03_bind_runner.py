#!/usr/bin/env python3
"""Opt-in bind qualification for the existing ROOT02 labeled R3 fixture."""
import argparse
import hashlib
import json
import pathlib
import re
import secrets
import shlex
import subprocess
import sys
import zipfile
import cb_root02_assess as r2

DOWNLOAD = pathlib.Path('/sdcard/Download')
TARGET = '/storage/emulated/0/StardewValley/desktop/Mods'
BIND_MARK = 'CB_BIND01\t'


def payload(path):
    with zipfile.ZipFile(path) as z:
        manifest = json.loads(z.read('payload-manifest.json'))
        if set(manifest) != {'bind.sh', 'root02.sh'}:
            raise ValueError('unexpected embedded payload')
        found = {k: z.read(k) for k in manifest}
    r2.need(all(hashlib.sha256(v).hexdigest() == manifest[k] for k, v in found.items()), 'embedded payload integrity')
    return found


def load_kit(kit):
    s = json.loads(r2.read(kit / 'session.json', 4096))
    r2.need(r2.TOKEN.fullmatch(s.get('token', '')) and type(s.get('user')) is int and s['user'] == 0 and s.get('label_mode') == 'app-parent-links', 'labeled user-0 ROOT02 session required')
    r2.need(not (kit / 'cleanup.tsv').exists(), 'R3 fixture already cleaned up')
    a = r2.assess(*(r2.read(kit / n) for n in ('prepare.tsv','first.tsv','first.log','second.tsv','second.log')))
    r2.need(a['root02'] == 'PRIVATE_ROOT_CREATED_LINKS_RESTART_PROVEN' and a['smapi_reference_match'] and a['label_mode'] == 'app-parent-links', 'R3 proof not qualified')
    r2.need(all(r2.norm(q['paths']['actual_mods_path']) == TARGET for q in (a['first'],a['second'])), 'R3 target differs from supported desktop Mods path')
    pre = r2.phase(r2.read(kit / 'prepare.tsv'), 'prepare')
    r2.need(pre[0]['token'] == s['token'], 'session token mismatches receipt')
    return s, pre, a


def discover(kit):
    if kit is not None:
        return pathlib.Path(kit), load_kit(pathlib.Path(kit))
    matches = []
    for d in sorted(DOWNLOAD.iterdir()):
        if not d.is_dir() or d.is_symlink() or not d.name.startswith('CB-ROOT02'): continue
        try: matches.append((d, load_kit(d)))
        except (OSError, ValueError, TypeError, KeyError): continue
    r2.need(len(matches) == 1, 'expected one qualified R3 kit; supply --kit /sdcard/Download/<existing-kit>')
    return matches[0]


def compare_identity(reference, current, *, allow_reboot=False):
    """Compare all immutable fields; only the historical boot may differ."""
    old, old_apks, _ = reference
    new, new_apks, _ = current
    fields = (r2.FIELDS | r2.LABEL_FIELDS) - {'phase', 'result'}
    if allow_reboot:
        fields -= {'boot'}
    mismatches = sorted(k for k in fields if old.get(k) != new.get(k))
    if old_apks != new_apks:
        mismatches.append('apk_sha256')
    r2.need(not mismatches, 'identity changed: ' + ', '.join(mismatches))
    return old['boot'] != new['boot']


def fresh_launcher(pre, before, prior):
    rebooted = compare_identity(pre, before, allow_reboot=True)
    r2.need(len(before[2]) == 1, 'exactly one live Cinderbox launcher process required')
    pid, (start, ns, ctx) = next(iter(before[2].items()))
    last = prior['second']
    r2.need(ctx == last['selinux_context'], 'launcher SELinux context changed')
    # Start ticks are comparable only within a boot. The root shell separately
    # confirms the current boot and launcher-only activity before mounting.
    r2.need(rebooted or int(start) > int(last['start']), 'start a fresh launcher process, not an existing game session')
    return rebooted, pid, start, ns, ctx


def capture_before(items, token):
    cmd = shlex.join(['/system/bin/sh','-s','--','capture',token,'0','label-links'])
    p = subprocess.run(['su','-c',cmd],input=items['root02.sh'],stdout=subprocess.PIPE,stderr=subprocess.PIPE,timeout=180)
    if p.stderr: print(p.stderr.decode(errors='replace')[:8192],file=sys.stderr)
    return p.returncode, p.stdout


def gate(data):
    fields = {}
    for ln in data.splitlines():
        if not ln.startswith(BIND_MARK): continue
        _, k, v = ln.split('\t', 2)
        if k == 'bind':
            fields.setdefault('bind', []).append(v)
        else:
            r2.need(k not in fields, 'duplicate bind receipt field: '+k)
            fields[k] = v
    return fields


def assess_bind(receipt, pre, prior, before):
    f=gate(receipt)
    r2.need('error' not in f and f.get('preflight') == 'PASS' and f.get('bind') == ['ACTIVE','CAPTURED'] and f.get('cleanup') == 'COMPLETE' and f.get('report_wait') == 'AUTO' and f.get('clone_payload') == 'PASS' and f.get('clone_post') == 'PASS', 'complete mount/capture/rollback receipt required')
    r2.need(f.get('target') == TARGET and f.get('original') == f.get('restored'), 'original target not restored')
    r2.need(f.get('source_node') == f.get('mounted_node') and f.get('store') == f.get('linked_node') and f.get('original') != f.get('mounted_node'), 'mount or linked identity not corroborated')
    for k in ('source_node','mounted_node','store','linked_node','original','restored','fixture_store','config_node'):
        r2.need(re.fullmatch(r'[0-9]+:[0-9]+',f.get(k,'')), 'invalid inode receipt')
    r2.need(re.fullmatch(r'[0-9]+',f.get('mount_id','')) and r2.NS.fullmatch(f.get('namespace','')), 'mount ID or namespace absent')
    cap=r2.phase(receipt,'capture')
    rebooted, *_ = fresh_launcher(pre, before, prior)
    compare_identity(before, cap)
    r2.need(f.get('boot') == before[0]['boot'], 'bind shell boot does not match launcher')
    report=r2.report(receipt,cap)
    ident=(report['start'], report['mount_namespace'], report['selinux_context'])
    r2.need(before[2].get(report['pid']) == ident and cap[2].get(report['pid']) == ident and str(report['pid']) == f.get('pid') and report['start'] == f.get('start') and report['mount_namespace'] == f.get('namespace') and str(report['uid']) == f.get('uid'), 'launcher, SMAPI and mount process do not correlate')
    last=prior['second']; paths=report['paths']; old=last['paths']
    r2.need((rebooted or int(report['start']) > int(last['start'])) and paths['smapi_mvid'].lower() == r2.PIN and paths['smapi_identity'] == old['smapi_identity'] and report['selinux_context'] == last['selinux_context'], 'not a new matching runtime')
    r2.need(all(v=='PASS' for v in report['findings'].values()), 'R3 private link access regressed')
    r2.need(r2.norm(paths['actual_mods_path']) == TARGET and r2.norm(paths['android_default_mods_path']) == TARGET, 'stock Mods path not retained')
    clone=f.get('clone_path','')
    r2.need(re.fullmatch(r'/data/user/0/com\.game\.cinderbox/files/cb-bind01-[0-9a-f]{16}/store',clone) and f['fixture_store'] != f['store'], 'invalid disposable store identity')
    r2.need(r2.norm(paths['probe_directory']) in {TARGET+'/CinderboxRootProbe02',clone}, 'linked probe did not load through bound root')
    return {'root03_bind':'ISOLATED_BIND_LINKED_MOD_LOADING_PROVEN','mount_namespace':f['namespace'],'mount_id':f['mount_id'],'source_inode':f['source_node'],'disposable_store_inode':f['store'],'original_fixture_store_inode':f['fixture_store'],'probe_config_inode':f['config_node'],'original_inode_restored':f['restored'],'report':report,'fixture_fingerprint':pre[0]['fixture_sha256'],'historical_boot':pre[0]['boot'],'test_boot':before[0]['boot'],'reboot_since_r3':rebooted,'native_redirect_proven':False,'production_storage_admitted':False,'persistent_bind_backend_admitted':False}


def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--kit',help='existing qualified R3 kit (auto-detected if unique)')
    ap.add_argument('action',choices=['inspect','test'])
    a=ap.parse_args()
    out=None
    try:
        items=payload(sys.argv[0]);kit,(s,pre,prior)=discover(a.kit)
        print('Using existing R3 kit:',kit,flush=True)
        out=DOWNLOAD/('CB-ROOT03-BIND01-'+secrets.token_hex(8));out.mkdir(mode=0o700)
        code,raw=capture_before(items,s['token']);(out/'before.tsv').write_bytes(raw)
        r2.need(code == 0,'R3 fixture or launcher capture failed; see before.tsv')
        before=r2.phase(raw.decode(),'capture')
        (out/'identity.json').write_text(json.dumps({'historical':pre[0], 'current':before[0], 'historical_apks':pre[1], 'current_apks':before[1]},indent=2)+'\n')
        rebooted,pid,start,ns,ctx=fresh_launcher(pre,before,prior)
        if rebooted: print('Device reboot detected; unchanged R3 fixture accepted, current boot pinned.',flush=True)
        print('Evidence directory:',out,flush=True)
        if a.action=='test':
            r2.need(sys.stdin.isatty(),'interactive Termux terminal required')
            print('This temporarily masks the real Mods directory ONLY in the isolated game namespace, loads the synthetic probe, then stops Cinderbox and restores the original view. No save loading.',flush=True)
            r2.need(input('Type TEST to continue: ').strip()=='TEST','cancelled')
        nonce=out.name.rsplit('-',1)[1]
        script=items['bind.sh'].decode(); root02=items['root02.sh'].decode()
        cmd=shlex.join(['/system/bin/nsenter','-t',str(pid),'-m','--','/system/bin/sh','-c',script,'--',a.action,str(pid),start,pre[0]['uid'],ns,s['token'],nonce,before[0]['boot'],root02])
        # No shared-storage script is executed as root. The root child needs
        # no terminal input; stdout is streamed into a new receipt.
        with (out/'bind.tsv').open('xb') as f:
            p=subprocess.Popen(['su','-c',cmd],stdin=subprocess.DEVNULL,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
            try:
                for line in iter(p.stdout.readline,b''):
                    f.write(line);f.flush();sys.stdout.write(line.decode(errors='replace'));sys.stdout.flush()
            except KeyboardInterrupt:
                # The foreground root command receives SIGINT too. Wait so its
                # trap can restore before returning; never kill the namespace holder.
                print('Waiting for root cleanup...',file=sys.stderr,flush=True)
                for line in iter(p.stdout.readline,b''): f.write(line);f.flush();sys.stdout.write(line.decode(errors='replace'))
            status=p.wait()
        r2.need(status==0,'root action refused or failed; preserve receipt')
        receipt=r2.read(out/'bind.tsv',256*1024)
        if a.action=='inspect':
            r2.need(gate(receipt).get('preflight')=='PASS','preflight incomplete')
            print('Read-only preflight passed; restart at launcher only if needed and run test.',flush=True)
        else:
            result=assess_bind(receipt,pre,prior,before)
            (out/'assessment.json').write_text(json.dumps(result,indent=2)+'\n');print(json.dumps(result,indent=2))
        print('Evidence:',out)
        return 0
    except (ValueError,OSError,TypeError,KeyError,subprocess.TimeoutExpired) as e:
        print('Stopped or unqualified:',e, 'Evidence:',out,file=sys.stderr)
        if out is not None and out.is_dir(): (out/'error.txt').write_text(str(e)+'\n')
        return 2


    finally:
        if out is not None and out.is_dir():
            try:
                with zipfile.ZipFile(out.with_suffix('.zip'),'x',compression=zipfile.ZIP_DEFLATED) as z:
                    for name in ('before.tsv','identity.json','bind.tsv','assessment.json','error.txt'):
                        if (out/name).is_file(): z.write(out/name,name)
                print('Share evidence ZIP:',out.with_suffix('.zip'),flush=True)
            except OSError as e:
                print('Evidence zip unavailable; share directory:',out,e,file=sys.stderr)


if __name__=='__main__': raise SystemExit(main())
