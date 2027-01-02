import hashlib
import os
from pathlib import Path
import stat
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / 'root-backend/bin/cbroot04'
# Only pure helpers from the real module. Do not execute Android dispatch or
# replace any device paths. The host copy tests use an isolated temp directory.
FUNCTIONS = SOURCE.read_text().split('# --- operational dispatch ---')[0]

def shell(body, *args):
    return subprocess.run(['bash', '-c', FUNCTIONS + '\nexport PATH=/usr/bin:/bin\n' + body,
                           'fixture', *map(str,args)], text=True, capture_output=True, timeout=12)

def h(value):
    return hashlib.sha256(value.encode()).hexdigest()

class Root04(unittest.TestCase):
    def test_path_policy(self):
        for value in ['a', '.a', 'group/.a', 'a space/asset', 'á/asset']:
            self.assertEqual(shell('safe_relative "$1"', value).returncode, 0, value)
        for value in ['', '/', 'a/../b', '../a', 'a//b', 'a/', './a', 'a\tb', 'a\nb']:
            self.assertNotEqual(shell('safe_relative "$1"', value).returncode, 0, value)

    def test_three_way_merge_preserves_config_cache_and_new_upstream(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d)
            base=p/'base'; local=p/'local'; remote=p/'remote'
            base.write_text(f'F\t{h("old config")}\tconfig.json\nF\t{h("old dll")}\tmod.dll\n')
            local.write_text(f'F\t{h("my config")}\tconfig.json\nF\t{h("old dll")}\tmod.dll\nD\t-\tcache\nF\t{h("cache")}\tcache/data\n')
            remote.write_text(f'F\t{h("old config")}\tconfig.json\nF\t{h("new dll")}\tmod.dll\n')
            result=shell('merge_plan "$1" "$2" "$3"',base,local,remote)
            self.assertEqual(result.returncode,0,result.stderr)
            rows={line.split('\t')[3]:line.split('\t')[:3] for line in result.stdout.splitlines()}
            self.assertEqual(rows['config.json'],['F',h('my config'),'L'])
            self.assertEqual(rows['mod.dll'],['F',h('new dll'),'S'])
            self.assertEqual(rows['cache/data'],['F',h('cache'),'L'])
            self.assertEqual(rows['cache'],['D','-','L'])

    def test_conflicting_changes_and_deletions(self):
        with tempfile.TemporaryDirectory() as d:
            base,local,remote=[Path(d)/x for x in ('base','local','remote')]
            base.write_text(f'F\t{h("base")}\tconfig.json\n')
            local.write_text(f'F\t{h("local")}\tconfig.json\n')
            remote.write_text(f'F\t{h("remote")}\tconfig.json\n')
            result=shell('merge_plan "$1" "$2" "$3"',base,local,remote)
            self.assertNotEqual(result.returncode,0)
            self.assertIn('CONFLICT config.json',result.stderr)
            local.write_text('')
            self.assertNotEqual(shell('merge_plan "$1" "$2" "$3"',base,local,remote).returncode,0)
            remote.write_text(base.read_text())
            result=shell('merge_plan "$1" "$2" "$3"',base,local,remote)
            self.assertEqual((result.returncode,result.stdout),(0,''))

    def test_real_copy_never_changes_source_permissions_or_contents(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d); stock=p/'stock'; stock.mkdir(mode=0o755)
            (stock/'config.json').write_text('config')
            (stock/'config.json').chmod(0o444)
            (stock/'script').write_text('program')
            (stock/'script').chmod(0o755)
            (stock/'cache').mkdir(mode=0o750)
            (stock/'cache'/'data').write_text('cache')
            (stock/'cache'/'data').chmod(0o640)
            source_before={x.relative_to(stock): (x.stat().st_ino,x.stat().st_mode,x.stat().st_uid,x.stat().st_gid,x.read_bytes() if x.is_file() else None) for x in [stock,*stock.rglob('*')]}
            dest=p/'new'; decisions=p/'decisions'
            decisions.write_text(f'D\t-\tS\tcache\nF\t{h("cache")}\tS\tcache/data\nF\t{h("config")}\tS\tconfig.json\nF\t{h("program")}\tS\tscript\n')
            # Host exercises real chmod/copy/chown to same uid. Stub only Android
            # SELinux calls and new root ownership, not file copying or modes.
            result=shell('uid=$(id -u); label=fixture; new_private_root_dir(){ mkdir -m "$2" "$1"; }; chcon(){ :; }; context(){ printf fixture; }; copy_slot "$1" "$2" "" "$3"',dest,stock,decisions)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            self.assertEqual(stat.S_IMODE((dest/'config.json').stat().st_mode),0o600)
            self.assertEqual(stat.S_IMODE((dest/'script').stat().st_mode),0o700)
            self.assertEqual(stat.S_IMODE((dest/'cache').stat().st_mode),0o700)
            (dest/'config.json').write_text('changed')
            (dest/'cache'/'new').write_text('new')
            (dest/'cache'/'new').rename(dest/'cache'/'renamed')
            (dest/'cache'/'renamed').unlink()
            source_after={x.relative_to(stock): (x.stat().st_ino,x.stat().st_mode,x.stat().st_uid,x.stat().st_gid,x.read_bytes() if x.is_file() else None) for x in [stock,*stock.rglob('*')]}
            self.assertEqual(source_before,source_after)
            self.assertNotEqual(shell('uid=$(id -u); label=fixture; new_private_root_dir(){ mkdir -m "$2" "$1"; }; copy_slot "$1" "$2" "" "$3"',dest,stock,decisions).returncode,0)

    def test_snapshot_rejects_links_and_preserves_metadata(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d); root=p/'mod'; root.mkdir(); (root/'a').write_text('a')
            result=shell('work="$1"; snapshot "$2" "$3"',p,root,p/'snapshot')
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            self.assertEqual((p/'snapshot').read_text(),f'F\t{h("a")}\ta\n')
            (root/'link').symlink_to('/etc/passwd')
            result=shell('work="$1"; snapshot "$2" "$3"',p,root,p/'snapshot')
            self.assertNotEqual(result.returncode,0)
            self.assertIn('LINKED_MOD_ASSET',result.stdout)

    def test_profile_generations_reuse_and_atomic_refresh(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d)
            stock = p/'stock'; stock.mkdir()
            mod = stock/'.mod'; mod.mkdir()
            (mod/'manifest.json').write_text('{"UniqueID":"fixture.mod","Version":"1"}')
            (mod/'config.json').write_text('default')
            (mod/'mod.dll').write_text('v1')
            plan = p/'plan'
            def stage(profile, action, witness=None):
                if witness is None:
                    plan.write_text(f'CBROOT04\t1\t{profile}\nfixture.mod\t.mod\n')
                else:
                    plan.write_text(f'CBROOT04\t2\t{profile}\nfixture.mod\t.mod\t{witness}\n')
                return shell("""
                    meta="$1/meta"; stock="$1/stock"; library="$1/private"
                    uid=$(id -u); gid=$(id -g); label=fixture
                    root_dir(){ [ -d "$1" ] && [ ! -L "$1" ] && [ "$(stat -c '%u:%g:%a' "$1")" = "$uid:$gid:$2" ]; }
                    root_file(){ [ -f "$1" ] && [ ! -L "$1" ] && [ "$(stat -c '%u:%g:%a' "$1")" = "$uid:$gid:600" ]; }
                    context(){ printf fixture; }; chcon(){ :; }
                    stock_safe(){ :; }; require_stopped(){ :; }
                    ensure_meta; ensure_library
                    read_plan < "$1/plan"
                    stage_profile "$2"
                """, p, action)
            def generation(result):
                self.assertEqual(result.returncode, 0, result.stdout+result.stderr)
                receipt = dict(line.split('\t')[1:] for line in result.stdout.splitlines() if line.startswith('CB_ROOT04\t'))
                link = next((p/'private'/'profiles'/receipt['generation']/'mods').iterdir())
                self.assertTrue(link.is_symlink())
                return link.resolve()
            first = generation(stage('first', 'prepare'))
            (first/'config.json').write_text('my settings')
            (first/'cache').mkdir()
            (first/'cache'/'data').write_text('my cache')
            self.assertEqual(first, generation(stage('second', 'prepare')))
            self.assertEqual(first, generation(stage('second', 'sync')))
            before = (p/'meta'/'catalog.tsv').read_bytes()
            wrong = stage('second', 'sync', h('wrong manifest'))
            self.assertNotEqual(wrong.returncode,0)
            self.assertIn('SOURCE_MANIFEST_CHANGED',wrong.stdout)
            self.assertEqual((p/'meta'/'catalog.tsv').read_bytes(),before)
            manifest_witness = hashlib.sha256((mod/'manifest.json').read_bytes()).hexdigest()
            self.assertEqual(first,generation(stage('second','sync',manifest_witness)))
            (mod/'manifest.json').write_text('{"UniqueID":"fixture.mod","Version":"2"}')
            (mod/'mod.dll').write_text('v2')
            self.assertNotEqual(stage('second', 'prepare').returncode, 0)
            second = generation(stage('second', 'sync'))
            self.assertNotEqual(first, second)
            self.assertEqual((second/'config.json').read_text(), 'my settings')
            self.assertEqual((second/'cache'/'data').read_text(), 'my cache')
            self.assertEqual((second/'mod.dll').read_text(), 'v2')
            self.assertEqual((first/'mod.dll').read_text(), 'v1')
            # Same manifest, different asset: automatic sync still sees it.
            (mod/'mod.dll').write_text('version-three-asset')
            third = generation(stage('second', 'sync'))
            self.assertNotEqual(second, third)
            self.assertEqual((third/'mod.dll').read_text(), 'version-three-asset')
            self.assertEqual((third/'config.json').read_text(), 'my settings')
            self.assertEqual(third, generation(stage('second', 'sync')))
            pointer = (p/'meta'/'catalog.tsv').read_bytes()
            (mod/'config.json').write_text('upstream changed')
            failed = stage('second', 'sync')
            self.assertNotEqual(failed.returncode, 0)
            self.assertIn('UPDATE_CONFLICT_RETAINED', failed.stdout)
            self.assertEqual((p/'meta'/'catalog.tsv').read_bytes(), pointer)
            self.assertEqual((second/'config.json').read_text(), 'my settings')

    def test_companion_uses_kernel_mount_master_without_fallback(self):
        client = (ROOT/'app/src/main/java/com/sdvsync/rootprofiles/RootProfileClient.kt').read_text()
        self.assertIn('"/system/bin/su", "-M", "-c"', client)
        self.assertEqual(client.count('ProcessBuilder('), 1)
        self.assertIn('ProcessBuilder(rootProfileCommand(action))', client)
        self.assertNotIn('ProcessBuilder("su"', client)
        code = SOURCE.read_text()
        self.assertIn('[ "$ns" != "$(readlink /proc/1/ns/mnt)" ]', code)
        self.assertIn('nsenter -t "$pid" -m --', code)

    def test_operation_lock_contends_and_survives_parent_fd_close(self):
        with tempfile.TemporaryDirectory() as d:
            lock = Path(d)/'operation.lock'
            fifo = Path(d)/'release'
            result = shell("""
                exec 9>>"$1"
                take_flock || die FIXTURE_ACQUIRE
                mkfifo "$2"
                # Child inherits the same open description; it must hold
                # the lock even when the parent closes its own descriptor.
                bash -c 'flock -n 9 9>&9 || exit 3; read -r unused < "$1"' fixture "$2" 9>&9 &
                child=$!
                exec 9>&-
                exec 8>>"$1"
                if flock -n 8 8>&8; then die FIXTURE_LOCK_LOST; fi
                printf 'release\n' > "$2"
                wait "$child"
                flock -n 8 8>&8 || die FIXTURE_LOCK_NOT_RELEASED
            """, lock, fifo)
            self.assertEqual(result.returncode, 0, result.stdout+result.stderr)

    def test_android_explicit_fd_inheritance_and_helper_guard(self):
        code = SOURCE.read_text()
        self.assertIn('then flock -n 9 9>&9', code)
        self.assertIn('busybox flock -n 9 9>&9', code)
        self.assertIn('-- _recover 9>&9', code)
        self.assertIn('-- _activate "$pid" "$start" "$ns" "$generation" 9>&9', code)
        self.assertIn('node "/proc/$$/fd/9"', code)
        self.assertIn('take_flock || die LOCK_REQUIRED', code)

    def test_plan_rows_android_portable_ancestor_checks(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d); work = p/'work'; work.mkdir(mode=0o700)
            def run(rows):
                plan = p/'plan'
                plan.write_text('CBROOT04\t1\tdefault\n' + ''.join(f'{a}\t{b}\n' for a,b in rows))
                return shell("""
                    meta="$1"; new_root_dir(){ mkdir -m "$2" "$1"; }
                    read_plan < "$1/plan"
                """,p)
            good = [('a','group/.Pack'), ('b','group/Pack2'), ('c','group2'), ('d','group/Pack/sub')]
            good += [(f'mod{x}',f'mods/subgroup{(x//4)}/mod{x}') for x in range(24)]
            self.assertEqual(run(good).returncode, 0)
            for rows in [
                [('a','group'),('b','group/child')],
                [('b','group/child'),('a','group')],
                [('a','deep/group'),('b','deep/group/child/sub')],
                [('a','group/.hidden'),('b','group/.hidden/sub')],
                [('a','same'),('b','same')],
                [('a','first'),('a','second')],
                [('a','folder'),('b','folder/../other')],
                [('a','folder'),('b','folder//sub')],
            ]:
                with self.subTest(rows=rows):
                    self.assertNotEqual(run(rows).returncode, 0)
            code = SOURCE.read_text()
            self.assertIn('n=split(p,parts,"/")', code)
            self.assertNotIn('while(sub(', code)

    def test_launcher_observation_classifies_absence_and_wrong_activity(self):
        with tempfile.TemporaryDirectory() as d:
            fixture=Path(d)/'activity'
            good = (
                '    * Task{example}\n'
                '    * Hist #0: ActivityRecord{example u0 com.game.cinderbox/.launcher.LauncherActivity t1}\n'
                '      app=ProcessRecord{example 123:com.game.cinderbox/u0a269}\n'
            )
            def observe(value):
                fixture.write_text(value)
                return shell('pid=123; uid=10269; FIXTURE="$1"; dumpsys(){ cat "$FIXTURE"; }; launcher_observation',fixture)
            self.assertEqual(observe(good).returncode,0)
            self.assertEqual(observe('').returncode,3)
            self.assertEqual(observe(good.split('      app=')[0]).returncode,3)
            self.assertEqual(observe(good.replace('123:', '124:')).returncode,2)
            self.assertEqual(observe(good.replace('.launcher.LauncherActivity','crc.MainActivity')).returncode,2)
            self.assertEqual(observe(good + good).returncode,2)
            self.assertEqual(observe(good + good.replace('.launcher.LauncherActivity','crc.MainActivity')).returncode,2)
            counter=Path(d)/'counter'
            counter.write_text('0')
            fixture.write_text(good)
            result=shell("""
                pid=123; uid=10269; fixture="$1"; counter="$2"
                identity(){ :; }; sleep(){ :; }
                dumpsys(){
                    n=$(cat "$counter"); n=$((n+1)); printf '%s' "$n" > "$counter"
                    if [ "$n" -gt 1 ]; then cat "$fixture"; fi
                }
                wait_launcher FINAL
            """,fixture,counter)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            self.assertEqual(counter.read_text(),'2')
            self.assertIn('records=0',result.stdout)
            self.assertIn('pid_matches=1',result.stdout)
            fixture.write_text(good.replace('.launcher.LauncherActivity','crc.MainActivity'))
            counter.write_text('0')
            result=shell("""
                pid=123; uid=10269; fixture="$1"; counter="$2"
                identity(){ :; }; sleep(){ :; }
                dumpsys(){ n=$(cat "$counter"); printf '%s' "$((n+1))" > "$counter"; cat "$fixture"; }
                wait_launcher FINAL
            """,fixture,counter)
            self.assertNotEqual(result.returncode,0)
            self.assertEqual(counter.read_text(),'1')
            self.assertIn('LAUNCH_ACTIVITY_CHANGED_FINAL',result.stdout)

    def test_prebind_guard_keeps_exact_stock_and_mount_checks(self):
        code=SOURCE.read_text()
        start=code.index('    wait_launcher FINAL')
        end=code.index('    mount --bind "$source" "$stock"',start)
        final=code[start:end]
        for required in ('identity || die','stock_safe || die','"$(node "$stock")" = "$original"',
                         'final_cover=$(covering_mount)', '"$final_cover" != "$cover"', 'LAUNCH_COVER_CHANGED'):
            self.assertIn(required,final)
        self.assertIn('emit activation_guard PASS',final)

    def test_root05_verified_manifest_and_metadata_witness(self):
        with tempfile.TemporaryDirectory() as d:
            p=Path(d); (p/'work').mkdir()
            stock=p/'stock'; stock.mkdir(); mod=stock/'mod'; mod.mkdir()
            (mod/'manifest.json').write_text('{"UniqueID":"fixture.mod"}')
            (mod/'asset').write_text('a')
            result=shell('work="$1/work"; stock_stamp "$1/stock/mod"',p)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            before=result.stdout.strip()
            self.assertEqual(len(before),64)
            (mod/'asset').write_text('different asset')
            self.assertNotEqual(shell('work="$1/work"; stock_stamp "$1/stock/mod"',p).stdout.strip(),before)
            plan=p/'plan'
            def validate(line):
                plan.write_text('CBROOT04\t2\tdefault\n'+line+'\n')
                return shell('meta="$1"; new_root_dir(){ mkdir -m "$2" "$1"; }; read_plan < "$1/plan"',p)
            self.assertEqual(validate('fixture.mod\tmod\t'+h('manifest')).returncode,0)
            self.assertNotEqual(validate('fixture.mod\tmod').returncode,0)
            self.assertNotEqual(validate('fixture.mod\tmod\tbad').returncode,0)
            self.assertIn('[ "$manifest" = "$expected_manifest" ] || die SOURCE_MANIFEST_CHANGED',SOURCE.read_text())

    def test_root05_uses_normal_profile_path_not_physical_worker(self):
        vm=(ROOT/'app/src/main/java/com/sdvsync/ui/viewmodels/ModManagerViewModel.kt').read_text()
        controls=(ROOT/'app/src/main/java/com/sdvsync/ui/screens/LocalProfileControls.kt').read_text()
        client=(ROOT/'app/src/main/java/com/sdvsync/rootprofiles/RootProfileClient.kt').read_text()
        service=(ROOT/'app/src/main/java/com/sdvsync/rootprofiles/RootProfileOperations.kt').read_text()
        self.assertIn('RootWorkspacePolicy.edit(root, source, mods, requests)',vm)
        self.assertIn('else dataStore.stageDeployment',vm)
        self.assertIn('if (RootWorkspaceStore.observe(context).value.enabled) return',vm)
        self.assertIn('RootEngineControls(model, state)',controls)
        self.assertIn('encodeVerified()',client)
        self.assertIn('onEvent(parts[1], parts[2])',client)
        self.assertIn('START_NOT_STICKY',service)
        self.assertIn('OperationNotifications.build',service)
        self.assertIn('if (result.launched)',service)
        self.assertIn('android:exported="false" android:foregroundServiceType="dataSync"',(ROOT/'app/src/main/AndroidManifest.xml').read_text())

    def test_no_global_mount_or_permission_repair(self):
        code=SOURCE.read_text()
        self.assertEqual(code.count('mount --bind "$source" "$stock"'),1)
        for forbidden in ('chmod -R','chown -R','chcon -R','rm -rf','setenforce ','umount -l','umount -f','mount --make-'):
            self.assertNotIn(forbidden,code)
        self.assertNotIn('chmod "$mode" "$incoming"',code)
        self.assertNotIn('chown "$uid:$uid" "$upstream"',code)
        self.assertIn('APK_CHANGED_REQUALIFY',code)
        self.assertIn('journal_write\n    # Check again',code)
        self.assertIn('mv "$work/catalog.new" "$meta/catalog.tsv"',code)
        self.assertIn('take_flock || die BUSY_OR_FLOCK_UNAVAILABLE',code)
        self.assertFalse((ROOT/'root-backend/service.sh').exists())
        self.assertFalse((ROOT/'root-backend/post-fs-data.sh').exists())


    def test_native_marker_generation_and_rollback_without_mount(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d)
            parent = p/'app'; parent.mkdir(); meta = p/'meta'; meta.mkdir()
            library = parent/'library'; library.mkdir()
            generation = 'a'*32
            source = library/'profiles'/generation/'mods'; source.mkdir(parents=True)
            st = source.stat()
            (meta/f'generation-{generation}').write_text(f'default\t{st.st_dev}:{st.st_ino}\n')
            script = """
                parent="$1"; meta="$2"; library="$3"; native_marker="$parent/smapi-mods-path.txt"
                generation="$4"; label=fixture
                root_dir(){ [ -d "$1" ] && [ ! -L "$1" ]; }
                root_file(){ [ -f "$1" ] && [ ! -L "$1" ]; }
                native_marker_owned(){ [ -f "$native_marker" ] && [ ! -L "$native_marker" ] && [ "$(stat -c %a "$native_marker")" = 644 ]; }
                context(){ printf fixture; }; chcon(){ :; }; require_stopped(){ :; }
                mount(){ die UNEXPECTED_MOUNT; }; nsenter(){ die UNEXPECTED_NAMESPACE; }
                native_publish
                native_marker_read
                [ "$native_previous" = "$generation" ]
            """
            result = shell(script,parent,meta,library,generation)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            marker = parent/'smapi-mods-path.txt'
            self.assertEqual(marker.read_text(),str(source)+'\n')
            result = shell(script.replace('native_publish\n','native_clear\n').replace('[ "$native_previous" = "$generation" ]','[ -z "$native_previous" ]'),parent,meta,library,generation)
            self.assertEqual(result.returncode,0,result.stdout+result.stderr)
            self.assertFalse(marker.exists())
            marker.symlink_to(source)
            result = shell(script,parent,meta,library,generation)
            self.assertNotEqual(result.returncode,0)
            self.assertIn('NATIVE_MARKER_UNKNOWN',result.stdout)
            self.assertTrue(marker.is_symlink())

    def test_native_catalog_refuses_unqualified_and_duplicate_apk(self):
        with tempfile.TemporaryDirectory() as d:
            catalog=Path(d)/'catalog'
            # Production catalog is unarmed. In the host test only, substitute
            # root owner observation with the current fixture owner's ID.
            raw=FUNCTIONS.replace('= "0:0:644" ] || die NATIVE_CATALOG_UNKNOWN','= "$(id -u):$(id -g):644" ] || die NATIVE_CATALOG_UNKNOWN')
            def check(rows, apk='a'*64):
                catalog.write_text(rows); catalog.chmod(0o644)
                return subprocess.run(['bash','-c',raw+'\nexport PATH=/usr/bin:/bin\nnative_catalog="$1"; fixture_apk="$2"; observe_apk(){ apk="$fixture_apk"; }; native_spec','fixture',str(catalog),apk],text=True,capture_output=True,timeout=12)
            first='\t'.join(['a'*64,'4.5.2.5','b'*40,'native-4.5.2.5','c'*64,'StardewModdingAPI.dll','d'*64])+'\n'
            second='\t'.join(['e'*64,'4.5.2.6','f'*40,'native-4.5.2.6','a'*64,'SMAPI.dll','b'*64])+'\n'
            self.assertNotEqual(check('# no admission\n').returncode,0)
            self.assertEqual(check(first+second).returncode,0)
            self.assertEqual(check(first+second, 'e'*64).returncode,0)
            self.assertNotEqual(check(first+first).returncode,0)
            self.assertNotEqual(check(first.replace('4.5.2.5','4.5.2.4')).returncode,0)

    def test_native_launch_does_not_bind_or_poll(self):
        code=SOURCE.read_text()
        dispatch=code.split('# --- operational dispatch ---')[1]
        native=dispatch.split('    native_launch)')[1].split('    prepare|launch|sync_launch|refresh)')[0]
        for needed in ('stage_profile sync','native_publish','native_runtime_ready','am start'):
            self.assertIn(needed,native)
        for forbidden in ('nsenter','mount --bind','wait_launcher','recover_inside'):
            self.assertNotIn(forbidden,native)
        self.assertIn('NATIVE_OVERRIDE_ACTIVE',dispatch)


    def test_committed_native_catalog_is_structurally_valid(self):
        seen = set()
        for line in (ROOT/'root-backend/native-catalog.tsv').read_text().splitlines():
            if not line or line.startswith('#'):
                continue
            apk, version, commit, tag, archive, name, core = line.split('\t')
            self.assertNotIn(apk, seen)
            seen.add(apk)
            for value in (apk, archive, core):
                self.assertRegex(value, r'^[a-f0-9]{64}$')
            self.assertRegex(commit, r'^[a-f0-9]{40}$')
            self.assertIn(version, ('4.5.2.5', '4.5.2.6'))
            self.assertEqual(tag, f'cb-native-{version}-{commit[:12]}')
            self.assertIn(name, ('SMAPI.dll', 'StardewModdingAPI.dll'))

    def test_private_inventory_detects_external_drift_without_writes(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d)
            lib = p / 'library'
            meta = p / 'meta'
            key1, key2, slot = 'a'*64, 'b'*64, 'c'*32
            for key in (key1, key2):
                (lib/'objects'/key/slot).mkdir(parents=True)
                (meta/'entries'/key).mkdir(parents=True)
                (meta/'entries'/key/(slot+'.tsv')).write_text('baseline')
                (lib/'objects'/key/slot/'manifest.json').write_text('original')
            (meta/'catalog.tsv').write_text(
                f'{key1}\t{slot}\t{h("original")}\n{key2}\t{slot}\t{h("original")}\n')
            command = r'''
library="$1"; meta="$2"; uid=$(id -u); label=fixture
root_dir() { [ -d "$1" ] && [ ! -L "$1" ]; }
root_file() { [ -f "$1" ] && [ ! -L "$1" ]; }
context() { printf fixture; }
inventory_observe
'''
            clean = shell(command, lib, meta)
            self.assertEqual(clean.returncode, 0, clean.stdout + clean.stderr)
            self.assertIn('inventory_tracked\t2', clean.stdout)
            self.assertIn('inventory_changed\t0', clean.stdout)
            (lib/'objects'/key1/slot/'manifest.json').write_text('external update')
            (lib/'objects'/key2/slot).rename(lib/'objects'/key2/('d'*32))
            (lib/'objects'/'external folder').mkdir()
            before = (meta/'catalog.tsv').read_bytes()
            drift = shell(command, lib, meta)
            self.assertEqual(drift.returncode, 0, drift.stdout + drift.stderr)
            self.assertIn('inventory_changed\t1', drift.stdout)
            self.assertIn('inventory_missing\t1', drift.stdout)
            self.assertIn('inventory_untracked\t2', drift.stdout)
            self.assertEqual(before, (meta/'catalog.tsv').read_bytes())
            self.assertEqual((lib/'objects'/key1/slot/'manifest.json').read_text(), 'external update')

if __name__=='__main__': unittest.main()
