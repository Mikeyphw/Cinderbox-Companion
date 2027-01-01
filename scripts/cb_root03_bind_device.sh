#!/system/bin/sh
# Invoked as verified embedded bytes in a sandboxed namespace, not from shared storage.
# Only Android user 0, Cinderbox's exact launcher process, and the R3 synthetic probe.
set -eu
pkg=com.game.cinderbox
target=/storage/emulated/0/StardewValley/desktop/Mods
log=/storage/emulated/0/StardewValley/desktop/ErrorLogs/SMAPI-latest.txt
emit() { printf 'CB_BIND01\t%s\t%s\n' "$1" "$2"; }
die() { emit error "$1"; exit 2; }
num() { case "$1" in ''|*[!0-9]*) return 1;; esac; }
[ "$(id -u)" = 0 ] || die ROOT_REQUIRED
[ "$#" = 9 ] || die ARGUMENTS
phase=$1 pid=$2 start=$3 uid=$4 ns=$5 token=$6 nonce=$7 boot=$8 capture_script=$9
case "$phase" in inspect|test) ;; *) die PHASE;; esac
for n in "$pid" "$start" "$uid"; do num "$n" || die IDENTITY; done
[ "$uid" -ge 10000 ] && [ "$uid" -lt 100000 ] || die USER_0_ONLY
[ "${#token}" = 32 ] && [ "${#nonce}" = 16 ] || die TOKEN
case "$token$nonce" in *[!0123456789abcdef]*) die TOKEN;; esac
printf '%s\n' "$ns" | grep -Eq '^mnt:\[[0-9]+\]$' || die NAMESPACE
parent=/data/user/0/$pkg/files
fixture=$parent/cb-root02-$token
scratch=$parent/cb-bind01-$nonce
source=$scratch/mods
store=$scratch/store
fixture_store=$fixture/store
link=$source/CinderboxRootProbe02
proc_start() { sed 's/^.*) //' "/proc/$1/stat" 2>/dev/null | awk '{print $20}'; }
proc_uid() { awk '/^Uid:/ {print $2 ":" $3}' "/proc/$1/status" 2>/dev/null; }
identity() {
    [ "$(cat /proc/sys/kernel/random/boot_id)" = "$boot" ] &&
    [ "$(proc_start "$pid")" = "$start" ] && [ "$(proc_uid "$pid")" = "$uid:$uid" ] &&
    [ "$(readlink "/proc/$pid/ns/mnt")" = "$ns" ] &&
    [ "$(tr '\000' '\n' < "/proc/$pid/cmdline" | head -1)" = "$pkg" ]
}
# Only authoritative task history records count. Android also includes
# orientation "source=ActivityRecord" references long after activities die.
launcher_records() {
    awk -v package="$pkg" -v expected_pid="$pid" -v expected_uid="u0a$((uid-10000))" '
        /^[[:space:]]*\* Task\{/ { active=0 }
        /^[[:space:]]*\* Hist[[:space:]]+#[0-9]+:/ {
            active=0
            for (i=1;i<=NF;i++) {
                if (index($i,package "/")!=1) continue
                count++
                component=substr($i,length(package)+2)
                if (i<2 || $(i-1)!="u0" ||
                    (component!=".launcher.LauncherActivity" &&
                     component!="com.game.cinderbox.launcher.LauncherActivity")) {
                    bad++
                    continue
                }
                active=1
            }
        }
        active && /^[[:space:]]*app=/ {
            app_count++
            if ($1 ~ /^app=ProcessRecord\{/ &&
                $2 == expected_pid ":" package "/" expected_uid "}") matched++
            active=0
        }
        END {
            printf "CB_BIND01_ACTIVITY records=%d nonlauncher=%d app_records=%d pid_matches=%d\n", count,bad,app_count,matched
            if (count!=1 || bad!=0 || app_count!=1 || matched!=1) exit 1
        }
    '
}
launcher_only() {
    activities=$(dumpsys activity activities) || return 1
    printf '%s\n' "$activities" | launcher_records
}
# Kernel threads have no userspace command line. An unreadable live userspace
# namespace is ambiguous and blocks mounting; do not assume it is separate.
exclusive() {
    self=$$
    for p in /proc/[0-9]*; do
        n=${p##*/}; [ "$n" = "$self" ] && continue
        # The common case requires only one readlink, not two extra forks
        # for every unrelated process. Inspect command lines only when needed.
        pn=$(readlink "$p/ns/mnt" 2>/dev/null) || {
            [ -d "$p" ] || continue
            [ -r "$p/cmdline" ] || { emit unverifiable_pid "$n"; return 1; }
            name=$(tr '\000' '\n' < "$p/cmdline" 2>/dev/null | head -1) || :
            [ -z "$name" ] || { emit unverifiable_pid "$n"; return 1; }
            continue
        }
        [ "$pn" = "$ns" ] || continue
        [ -r "$p/cmdline" ] || { [ ! -d "$p" ] && continue; emit unverifiable_pid "$n"; return 1; }
        name=$(tr '\000' '\n' < "$p/cmdline" 2>/dev/null | head -1) || :
        who=$(proc_uid "$n" || :)
        [ "$who" = "$uid:$uid" ] || { emit foreign_namespace_pid "$n"; return 1; }
        case "$name" in "$pkg"|"$pkg":*) ;; *) emit foreign_namespace_pid "$n"; return 1;; esac
    done
}
exact_mount() { awk -v t="$target" '$5==t {print $1}' /proc/self/mountinfo; }
children_mount() { awk -v t="$target/" 'index($5,t)==1 {print $1}' /proc/self/mountinfo; }
covering_mount() {
    awk -v t="$target" '$5=="/" || index(t,$5 "/")==1 {if(length($5)>best){best=length($5);line=$0}} END {if(best)print line;else exit 1}' /proc/self/mountinfo
}
# Match only the compact JSON emitted by this exact probe and live process.
# The complete JSON and all findings are still independently parsed in Python.
report_filter() {
    awk -v t="$token" -v p="$pid" -v s="$start" -v n="$ns" '
        index($0, "CB_ROOT02_REPORT ") &&
        index($0, "\"token\":\"" t "\"") &&
        index($0, "\"pid\":" p ",") &&
        index($0, "\"start\":\"" s "\"") &&
        index($0, "\"mount_namespace\":\"" n "\"") { print }
    '
}
current_reports() {
    [ -r "$log" ] || return 0
    size=$(stat -c %s "$log" 2>/dev/null) || return 0
    num "$size" && [ "$size" -le 67108864 ] || die LOG_TOO_LARGE
    report_filter < "$log"
}
log_diagnostics() {
    # On failure retain bounded, probe-specific hints without treating old
    # logs as current proof or dumping unrelated user logs.
    [ -r "$log" ] || { printf 'CB_BIND01_DIAG log_unavailable\n'; return 0; }
    size=$(stat -c %s "$log" 2>/dev/null) || return 0
    printf 'CB_BIND01_DIAG log_bytes=%s\n' "$size"
    num "$size" && [ "$size" -le 67108864 ] || return 0
    awk '/CinderboxRootProbe02|CB_ROOT02|CB-ROOT02/ && !/CB_ROOT02_REPORT / {
        if (n++<30) print "CB_BIND01_DIAG " substr($0,1,500)
    }' "$log" || :
}
uptime_seconds() { awk '{print int($1)}' /proc/uptime; }
node() { stat -Lc '%d:%i' "$1"; }
context() { ls -ldZ "$1" | awk '{for(i=1;i<=NF;i++)if($i~/^u:object_r:app_data_file:s0(:c[0-9]+(,c[0-9]+)*)?$/){print $i;n++}} END{if(n!=1)exit 1}'; }
[ "$(getenforce)" = Enforcing ] || die SELINUX_NOT_ENFORCING
identity || die PROCESS_CHANGED
[ "$(readlink /proc/self/ns/mnt)" = "$ns" ] || die WRONG_NAMESPACE
init_ns=$(readlink /proc/1/ns/mnt) || die INIT_NAMESPACE_UNKNOWN
[ -n "$init_ns" ] && [ "$ns" != "$init_ns" ] || die INIT_NAMESPACE
launcher_only || die OPEN_LAUNCHER_ONLY
exclusive || die NAMESPACE_NOT_EXCLUSIVE
[ -d "$target" ] && [ ! -L "$target" ] || die REAL_MODS_NOT_DIRECTORY
[ "$(readlink -f "$target")" = "$target" ] || die TARGET_ALIAS_UNPROVEN
[ -z "$(exact_mount)" ] && [ -z "$(children_mount)" ] || die EXISTING_OR_NESTED_MOUNT
cover=$(covering_mount) || die COVERING_MOUNT_UNKNOWN
printf '%s\n' "$cover" | awk '{for(i=7;i<=NF&&$i!="-";i++)if($i~/^shared:/)exit 1}' || die SHARED_PROPAGATION
[ -d "$fixture/mods" ] && [ -d "$fixture_store" ] && [ ! -L "$fixture_store" ] || die FIXTURE_MISSING
[ "$(cat "$fixture_store/marker")" = "CB_ROOT02:$token" ] || die FIXTURE_MARKER
[ "$(readlink "$fixture/mods/CinderboxRootProbe02")" = ../store ] || die FIXTURE_LINK
label=$(context "$parent") || die PARENT_CONTEXT
case "$label" in u:object_r:app_data_file:s0:c*) ;; *) die NO_MCS;; esac
[ "$(context "$fixture/mods/CinderboxRootProbe02")" = "$label" ] || die LINK_CONTEXT
[ "$(cat "/proc/$pid/attr/current" | tr -d '\000\n' | cut -d: -f4-)" = "$(printf '%s' "$label" | cut -d: -f4-)" ] || die PROCESS_MCS
original=$(node "$target") || die TARGET_IDENTITY
fixtureid=$(node "$fixture_store") || die STORE_IDENTITY
emit boot "$boot"; emit namespace "$ns"; emit pid "$pid"; emit start "$start"; emit uid "$uid"; emit target "$target"; emit original "$original"; emit fixture_store "$fixtureid"; emit covering_mount "$cover"
emit preflight PASS
[ "$phase" = test ] || exit 0
# Root shell holds the isolated namespace for the whole test. Cleanup is
# best-effort on interruption and always verifies our exact mount identity.
created=0; source_created=0; store_created=0; mount_attempt=0; mount_id=; sourceid=; storeid=; scratchid=; configid=
cleanup() {
    rc=$?; trap - EXIT HUP INT TERM
    if [ "$mount_attempt" = 1 ]; then
        [ "$rc" = 0 ] || log_diagnostics
        # Title-only test: stop the package before removing its temporary view.
        if ! cmd activity force-stop --user 0 "$pkg" >/dev/null 2>&1; then emit cleanup FORCE_STOP_FAILED; exit 3; fi
        for tries in 1 2 3 4 5; do
            live=0
            for proc in /proc/[0-9]*; do
                who=$(proc_uid "${proc##*/}" || :); [ "$who" != "$uid:$uid" ] || live=1
            done
            [ "$live" = 0 ] && break
            sleep 1
        done
        [ "$live" = 0 ] || { emit cleanup APP_STILL_LIVE; exit 3; }
        observed=$(exact_mount)
        if [ -n "$observed" ]; then
            # A failed/interrupted mount command may have succeeded. Identify
            # only our source root, never unmount an unknown overlay.
            if [ -z "$sourceid" ] || [ "$(node "$source" 2>/dev/null || :)" != "$sourceid" ] || [ "$(node "$target" 2>/dev/null || :)" != "$sourceid" ] || { [ -n "$mount_id" ] && [ "$observed" != "$mount_id" ]; }; then
                emit cleanup UNKNOWN_MOUNT_RETAINED; exit 3
            fi
            if ! umount "$target"; then emit cleanup UNMOUNT_FAILED; exit 3; fi
        fi
        [ -z "$(exact_mount)" ] && [ "$(node "$target")" = "$original" ] || { emit cleanup ORIGINAL_NOT_RESTORED; exit 3; }
        emit restored "$original"
    fi
    if [ "$created" = 1 ]; then
        [ -n "$scratchid" ] && [ "$(node "$scratch" 2>/dev/null || :)" = "$scratchid" ] && [ ! -L "$scratch" ] || { emit cleanup SCRATCH_IDENTITY_UNKNOWN; exit 3; }
        if [ "$source_created" = 1 ]; then
            [ -n "$sourceid" ] && [ "$(node "$source" 2>/dev/null || :)" = "$sourceid" ] && [ ! -L "$source" ] || { emit cleanup SCRATCH_SOURCE_UNKNOWN; exit 3; }
            if [ -L "$link" ] && [ "$(readlink "$link")" = "$store" ]; then rm "$link" || { emit cleanup LINK_REMOVE_FAILED; exit 3; }; fi
            rmdir "$source" || { emit cleanup SCRATCH_SOURCE_RETAINED; exit 3; }
        fi
        if [ "$store_created" = 1 ]; then
            [ -n "$storeid" ] && [ "$(node "$store" 2>/dev/null || :)" = "$storeid" ] && [ ! -L "$store" ] || { emit cleanup SCRATCH_STORE_UNKNOWN; exit 3; }
            for name in marker CinderboxRootProbe02.dll manifest.json config.json; do
                file=$store/$name
                [ ! -L "$file" ] || { emit cleanup SCRATCH_FILE_UNKNOWN; exit 3; }
                if [ -e "$file" ]; then
                    [ -f "$file" ] && rm "$file" || { emit cleanup SCRATCH_FILE_RETAINED; exit 3; }
                fi
            done
            rmdir "$store" || { emit cleanup SCRATCH_STORE_RETAINED; exit 3; }
        fi
        rmdir "$scratch" || { emit cleanup SCRATCH_RETAINED; exit 3; }
    fi
    emit cleanup COMPLETE
    exit "$rc"
}
trap cleanup EXIT
trap 'exit 130' HUP INT TERM
# The R3 fixture is intentionally root-owned and immutable. SMAPI ReadConfig
# writes JSON back to disk, so deploy a disposable exact copy of four files,
# with only its config app-owned/writable. Never chmod/chown the R3 originals.
[ ! -e "$scratch" ] && [ ! -L "$scratch" ] || die SCRATCH_EXISTS
mkdir -m 755 "$scratch" || die SCRATCH_CREATE
created=1
scratchid=$(node "$scratch") || die SCRATCH_IDENTITY
chcon "$label" "$scratch" || die SCRATCH_LABEL
mkdir -m 755 "$source" || die SCRATCH_SOURCE_CREATE
source_created=1
sourceid=$(node "$source") || die SCRATCH_SOURCE_IDENTITY
chcon "$label" "$source" || die SCRATCH_SOURCE_LABEL
mkdir -m 755 "$store" || die SCRATCH_STORE_CREATE
store_created=1
storeid=$(node "$store") || die SCRATCH_STORE_IDENTITY
chcon "$label" "$store" || die SCRATCH_STORE_LABEL
[ "$storeid" != "$fixtureid" ] && [ "$(context "$scratch")" = "$label" ] &&
[ "$(context "$source")" = "$label" ] && [ "$(context "$store")" = "$label" ] || die SCRATCH_CONTEXT
hash_file() { sha256sum "$1" | awk '{print $1}'; }
clone_equal() {
    for name in "$@"; do
        [ -f "$fixture_store/$name" ] && [ ! -L "$fixture_store/$name" ] &&
        [ -f "$store/$name" ] && [ ! -L "$store/$name" ] || return 1
        original_hash=$(hash_file "$fixture_store/$name") || return 1
        copied_hash=$(hash_file "$store/$name") || return 1
        [ "${#original_hash}" -eq 64 ] && [ "$original_hash" = "$copied_hash" ] || return 1
    done
}
for name in marker CinderboxRootProbe02.dll manifest.json config.json; do
    [ -f "$fixture_store/$name" ] && [ ! -L "$fixture_store/$name" ] || die FIXTURE_FILE
    [ ! -e "$store/$name" ] && [ ! -L "$store/$name" ] || die SCRATCH_FILE_EXISTS
    (umask 077; cat "$fixture_store/$name" > "$store/$name") || die SCRATCH_COPY
    chcon "$label" "$store/$name" || die SCRATCH_FILE_LABEL
    chmod 0444 "$store/$name" || die SCRATCH_FILE_MODE
    [ "$(context "$store/$name")" = "$label" ] || die SCRATCH_FILE_CONTEXT
done
clone_equal marker CinderboxRootProbe02.dll manifest.json config.json || die CLONE_CONTENT_MISMATCH
chown "$uid:$uid" "$store/config.json" || die SCRATCH_CONFIG_OWNER
chmod 0644 "$store/config.json" || die SCRATCH_CONFIG_MODE
configid=$(node "$store/config.json") || die SCRATCH_CONFIG_IDENTITY
config_ready() {
    [ -f "$store/config.json" ] && [ ! -L "$store/config.json" ] &&
    [ "$(node "$store/config.json")" = "$configid" ] &&
    [ "$(stat -c '%u:%g:%a' "$store/config.json")" = "$uid:$uid:644" ] &&
    [ "$(context "$store/config.json")" = "$label" ]
}
config_ready || die SCRATCH_CONFIG_NOT_WRITABLE
ln -s "$store" "$link" || die SCRATCH_LINK
chcon -h "$label" "$link" || die SCRATCH_LINK_LABEL
[ "$(context "$link")" = "$label" ] && [ "$(node "$link")" = "$storeid" ] || die SCRATCH_LINK_IDENTITY
emit store "$storeid"; emit clone_path "$store"; emit config_node "$configid"; emit clone_payload PASS
# Repeat guards immediately before the only mount operation.
identity && launcher_only && exclusive || die PRE_MOUNT_GUARD
[ -z "$(exact_mount)" ] && [ -z "$(children_mount)" ] && [ "$(node "$target")" = "$original" ] || die TARGET_CHANGED
[ "$(covering_mount)" = "$cover" ] || die PROPAGATION_CHANGED
# A current-process report before bind means we are too late to qualify.
preexisting=$(current_reports) || die PRE_MOUNT_LOG_READ
[ -z "$preexisting" ] || die PREEXISTING_CURRENT_REPORT
mount_attempt=1
mount --bind "$source" "$target" || die BIND_FAILED
mount_id=$(exact_mount); num "$mount_id" || die MOUNT_ID
[ "$(node "$source")" = "$sourceid" ] && [ "$(node "$target")" = "$sourceid" ] && [ "$(node "$target/CinderboxRootProbe02")" = "$storeid" ] &&
[ "$(readlink "$target/CinderboxRootProbe02")" = "$store" ] && [ "$(node "$target/CinderboxRootProbe02/config.json")" = "$configid" ] && [ "$(ls -A "$target" | wc -l)" -eq 1 ] || die MOUNT_VIEW
emit mount_id "$mount_id"; emit mounted_node "$(node "$target")"; emit source_node "$(node "$source")"; emit linked_node "$(node "$target/CinderboxRootProbe02")"
deadline=$(uptime_seconds) || die CLOCK_UNAVAILABLE
num "$deadline" || die CLOCK_UNAVAILABLE
deadline=$((deadline+300))
emit bind ACTIVE
printf '\nOpen Cinderbox and press Play now. Do not load a save.\nThe probe is captured automatically; Cinderbox will close when captured. No Enter key needed.\nMaximum wait 5 minutes; Ctrl+C cancels and restores.\n' >&2
# Switching apps can interrupt mksh read/select. Use a bounded monotonic
# polling loop with no terminal input; ignore unrelated interrupted sleeps.
while :; do
    now=$(uptime_seconds) || die CLOCK_UNAVAILABLE
    num "$now" || die CLOCK_UNAVAILABLE
    [ "$now" -lt "$deadline" ] || die PROBE_REPORT_TIMEOUT
    identity || die LAUNCH_PROCESS_CHANGED
    report=$(current_reports) || die LOG_READ_FAILED
    [ -z "$report" ] || break
    sleep 2 || :
done
identity || die LAUNCH_PROCESS_CHANGED
[ "$(exact_mount)" = "$mount_id" ] && [ "$(node "$source")" = "$sourceid" ] && [ "$(node "$target")" = "$sourceid" ] && [ "$(node "$target/CinderboxRootProbe02")" = "$storeid" ] || die ACTIVE_VIEW_CHANGED
[ "$(getenforce)" = Enforcing ] || die SELINUX_CHANGED
[ "${#report}" -le 16384 ] && [ "$(printf '%s\n' "$report" | wc -l)" -eq 1 ] || die MANAGED_REPORT_AMBIGUOUS
config_ready && clone_equal marker CinderboxRootProbe02.dll manifest.json || die CLONE_CHANGED
[ "$(node "$target/CinderboxRootProbe02/config.json")" = "$configid" ] || die CONFIG_VIEW_CHANGED
emit clone_post PASS; emit report_wait AUTO
printf '%s\n' "$report"
# Re-correlate the full R3 fixture fingerprint, labels, APK and live process
# before its namespace disappears. Only read operations in this embedded command.
/system/bin/sh -c "$capture_script" -- capture "$token" 0 label-links || die ROOT02_POST_CAPTURE_FAILED
emit bind CAPTURED
# EXIT trap stops Cinderbox and restores the original view, before Python assesses.
