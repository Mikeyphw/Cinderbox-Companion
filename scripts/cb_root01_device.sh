#!/system/bin/sh
# Opt-in physical qualification. Never modifies Cinderbox's namespace or Mods.
# Usage: su -c 'sh /path/cb_root01_device.sh prepare|capture|cleanup TOKEN [USER_ID]'
set -u
die() { printf 'CB_ROOT01\terror\t%s\n' "$1"; exit 2; }
emit() { printf 'CB_ROOT01\t%s\t%s\n' "$1" "$2"; }
[ "$(id -u)" = 0 ] || die ROOT_REQUIRED
[ "$#" -ge 2 ] && [ "$#" -le 3 ] || die USAGE
action=$1
token=$2
user_id=${3:-0}
[ "${#token}" = 32 ] || die INVALID_TOKEN
case "$token" in *[!0123456789abcdef]*) die INVALID_TOKEN ;; esac
case "$user_id" in ''|*[!0-9]*) die INVALID_USER ;; esac
[ "${#user_id}" -le 5 ] || die INVALID_USER
package=com.game.cinderbox
base=/data/local/tmp/cb-root01-$token
marker=CB_ROOT01:$token
# Values used in single-line protocol fields must not be arbitrary log content.
valid_ns() { printf '%s\n' "$1" | grep -Eq '^mnt:\[[0-9]+\]$'; }
valid_context() { [ "${#1}" -ge 1 ] && [ "${#1}" -le 256 ] && printf '%s\n' "$1" | LC_ALL=C grep -Eq '^[A-Za-z0-9_:,.-]+$'; }
read_context() { tr -d '\000\r\n' < "$1" 2>/dev/null; }
fixture_ok() {
    [ -d "$base" ] && [ ! -L "$base" ] &&
    [ "$(stat -c %u "$base" 2>/dev/null)" = 0 ] &&
    [ "$(readlink -f "$base")" = "$base" ] &&
    [ -d "$base/store" ] && [ ! -L "$base/store" ] &&
    [ -d "$base/active" ] && [ ! -L "$base/active" ] &&
    [ -d "$base/view" ] && [ ! -L "$base/view" ] &&
    [ -f "$base/store/marker" ] && [ ! -L "$base/store/marker" ] &&
    [ "$(cat "$base/store/marker")" = "$marker" ] &&
    [ "$(readlink "$base/active/relative")" = ../store ] &&
    [ "$(readlink "$base/active/absolute")" = "$base/store" ]
}
identity() {
    uid=$(pm list packages -U --user "$user_id" "$package" 2>/dev/null |
        awk -v p="package:$package" '$1==p && $2~/^uid:[0-9]+$/ {sub(/^uid:/,"",$2);print $2}')
    case "$uid" in ''|*[!0-9]*) die PACKAGE_UID_UNAVAILABLE ;; esac
    [ "$uid" -ge 10000 ] || die UNEXPECTED_PACKAGE_UID
    sdk=$(getprop ro.build.version.sdk)
    case "$sdk" in ''|*[!0-9]*) die SDK_UNAVAILABLE ;; esac
    enforcing=$(getenforce 2>/dev/null || printf Unknown)
    case "$enforcing" in Enforcing|Permissive|Disabled) ;; *) enforcing=Unknown ;; esac
    root_ns=$(readlink /proc/self/ns/mnt) || die ROOT_NAMESPACE_UNAVAILABLE
    valid_ns "$root_ns" || die ROOT_NAMESPACE_INVALID
    emit package "$package"
    emit user "$user_id"
    emit uid "$uid"
    emit sdk "$sdk"
    emit selinux "$enforcing"
    emit root_namespace "$root_ns"
    # Fingerprint every APK/split without reading or publishing its contents.
    apk_paths=$(pm path --user "$user_id" "$package") || die PACKAGE_APK_UNAVAILABLE
    [ -n "$apk_paths" ] || die PACKAGE_APK_UNAVAILABLE
    apk_count=0
    oldifs=$IFS
    IFS='
'
    for line in $apk_paths; do
        case "$line" in package:/*/*.apk) ;; *) die INVALID_APK_PATH ;; esac
        apk=${line#package:}
        [ -f "$apk" ] || die APK_MISSING
        hash=$(sha256sum "$apk" | awk '{print $1}') || die APK_HASH_FAILED
        printf '%s\n' "$hash" | grep -Eq '^[0-9a-f]{64}$' || die APK_HASH_FAILED
        emit apk_sha256 "$hash"
        apk_count=$((apk_count+1))
        [ "$apk_count" -le 64 ] || die APK_LIMIT
    done
    IFS=$oldifs
    [ "$apk_count" -gt 0 ] || die PACKAGE_APK_UNAVAILABLE
}
mount_for() {
    # Report covering mount's filesystem, ID and device; no arbitrary mount paths.
    awk -v want="$2" '
      ($5=="/" || want==$5 || index(want,$5 "/")==1) && length($5)>best {
        best=length($5); id=$1; dev=$3; fs="";
        for(i=7;i<NF;i++) if($i=="-"){fs=$(i+1);break}
      }
      END { if(best && fs~/^[A-Za-z0-9_.-]+$/ && id~/^[0-9]+$/ && dev~/^[0-9]+:[0-9]+$/)
              printf "%s,%s,%s",id,dev,fs; else printf "unknown" }
    ' "$1" 2>/dev/null
}
bind_fixture() {
    if ! command -v unshare >/dev/null 2>&1; then emit isolated_bind UNAVAILABLE; emit isolated_bind_detail NO_UNSHARE; return; fi
    # No app mount namespace is joined for mutation. Only a detached private namespace.
    if detail=$(unshare -m /system/bin/sh -c '
        parent=$1; base=$2; marker=$3
        current=$(readlink /proc/self/ns/mnt) || { echo NAMESPACE_ID_FAILED; exit 4; }
        [ -n "$current" ] && [ "$current" != "$parent" ] || { echo NAMESPACE_NOT_ISOLATED; exit 4; }
        mount --make-rprivate / || { echo PRIVATE_PROPAGATION_FAILED; exit 4; }
        mounted=0
        cleanup() { if [ "$mounted" = 1 ]; then umount "$base/view" || return 1; fi; }
        trap cleanup EXIT
        trap "exit 5" HUP INT TERM
        mount --bind "$base/active" "$base/view" || { echo BIND_FAILED; exit 5; }
        mounted=1
        [ -L "$base/view/relative" ] && [ -L "$base/view/absolute" ] &&
           [ "$(cat "$base/view/relative/marker")" = "$marker" ] &&
           [ "$(cat "$base/view/absolute/marker")" = "$marker" ] || { echo BIND_READ_FAILED; exit 5; }
        umount "$base/view" || { echo UNMOUNT_FAILED; exit 5; }
        mounted=0
        [ ! -e "$base/view/relative" ] || { echo DETACHED_VIEW_NOT_EMPTY; exit 5; }
        trap - EXIT
    ' cb-root01 "$root_ns" "$base" "$marker" 2>/dev/null); then
        [ ! -e "$base/view/relative" ] && [ ! -L "$base/view/relative" ] || die PRIVATE_BIND_LEAK
        emit isolated_bind PASS
        emit isolated_bind_detail PASS
    else
        [ ! -e "$base/view/relative" ] && [ ! -L "$base/view/relative" ] || die PRIVATE_BIND_LEAK
        emit isolated_bind FAIL_OR_UNAVAILABLE
        case "$detail" in NAMESPACE_ID_FAILED|NAMESPACE_NOT_ISOLATED|PRIVATE_PROPAGATION_FAILED|BIND_FAILED|BIND_READ_FAILED|UNMOUNT_FAILED|DETACHED_VIEW_NOT_EMPTY) ;; *) detail=UNSHARE_OR_CHILD_FAILED ;; esac
        emit isolated_bind_detail "$detail"
    fi
}
start_time() {
    # stat fields after the final ')' start at field 3; starttime is field 22.
    sed 's/^.*) //' "$1/stat" 2>/dev/null | awk '{print $20}'
}
emit protocol 1
emit phase "$action"
emit token "$token"
case "$action" in
    prepare)
        identity
        umask 077
        # Exclusive create, never reuse or replace a pre-existing path.
        mkdir "$base" || die FIXTURE_EXISTS_OR_DENIED
        # Best-effort rollback of our own partial prepare. Never recurse or follow a
        # replaced directory; a leak or unexpected residue requires manual inspection.
        prepared=0
        rollback_prepare() {
            [ "$prepared" = 0 ] || return 0
            [ -d "$base" ] && [ ! -L "$base" ] &&
                [ "$(readlink -f "$base")" = "$base" ] &&
                [ "$(stat -c %u "$base" 2>/dev/null)" = 0 ] || return 0
            for folder in "$base/store" "$base/active" "$base/view"; do
                [ ! -L "$folder" ] || return 0
            done
            [ ! -e "$base/view/relative" ] && [ ! -L "$base/view/relative" ] || return 0
            [ ! -L "$base/active/relative" ] || rm "$base/active/relative"
            [ ! -L "$base/active/absolute" ] || rm "$base/active/absolute"
            [ ! -f "$base/store/marker" ] || rm "$base/store/marker"
            rmdir "$base/active" "$base/store" "$base/view" "$base" 2>/dev/null || :
        }
        trap rollback_prepare EXIT
        trap 'exit 2' HUP INT TERM
        mkdir "$base/store" "$base/active" "$base/view" || die FIXTURE_CREATE_FAILED
        printf '%s\n' "$marker" > "$base/store/marker" || die MARKER_CREATE_FAILED
        ln -s ../store "$base/active/relative" || die RELATIVE_LINK_FAILED
        ln -s "$base/store" "$base/active/absolute" || die ABSOLUTE_LINK_FAILED
        # Only these newly created directories and marker are readable; do not
        # modify ownership, existing ancestors, SELinux labels or game storage.
        chmod 0444 "$base/store/marker" &&
            chmod 0755 "$base" "$base/store" "$base/active" "$base/view" || die FIXTURE_MODE_FAILED
        fixture_ok || die FIXTURE_INVALID
        emit candidate_mount "$(mount_for /proc/self/mountinfo "$base")"
        [ "$(cat "$base/active/relative/marker")" = "$marker" ] && [ "$(cat "$base/active/absolute/marker")" = "$marker" ] || die ROOT_LINK_READ_FAILED
        emit root_symlink PASS
        bind_fixture
        prepared=1
        trap - EXIT HUP INT TERM
        emit result PREPARED
        ;;
    capture)
        fixture_ok || die FIXTURE_INVALID
        identity
        found=0
        for proc in /proc/[0-9]*; do
            [ -r "$proc/status" ] || continue
            proc_uid=$(awk '/^Uid:/ {print $2 ":" $3}' "$proc/status" 2>/dev/null)
            [ "$proc_uid" = "$uid:$uid" ] || continue
            pid=${proc##*/}
            start=$(start_time "$proc")
            ns=$(readlink "$proc/ns/mnt" 2>/dev/null) || continue
            valid_ns "$ns" || continue
            context=$(read_context "$proc/attr/current") || continue
            valid_context "$context" || continue
            case "$start" in ''|*[!0-9]*) continue ;; esac
            candidate=$(mount_for "$proc/mountinfo" "$base")
            mods=$(mount_for "$proc/mountinfo" "/storage/emulated/$user_id/StardewValley/desktop/Mods")
            # Read-only visibility in the target mount namespace. Still ROOT context.
            visibility=UNAVAILABLE
            ns_detail=NO_NSENTER
            if command -v nsenter >/dev/null 2>&1; then
                if ns_detail=$(nsenter -t "$pid" -m /system/bin/sh -c '
                    [ -L "$1/active/relative" ] && [ -L "$1/active/absolute" ] &&
                    [ "$(cat "$1/store/marker")" = "$2" ] &&
                    [ "$(cat "$1/active/relative/marker")" = "$2" ] &&
                    [ "$(cat "$1/active/absolute/marker")" = "$2" ] || { echo NAMESPACE_READ_FAILED; exit 5; }
                ' cb-root01 "$base" "$marker" 2>/dev/null); then
                    visibility=PASS; ns_detail=PASS
                else
                    visibility=FAIL_OR_UNAVAILABLE
                    [ "$ns_detail" = NAMESPACE_READ_FAILED ] || ns_detail=NSENTER_OR_CHILD_FAILED
                fi
            fi
            [ "$(start_time "$proc")" = "$start" ] && [ "$(readlink "$proc/ns/mnt" 2>/dev/null)" = "$ns" ] || continue
            printf 'CB_ROOT01\tprocess\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$pid" "$start" "$ns" "$context" "$candidate" "$mods" "$visibility" "$ns_detail"
            found=$((found+1))
            [ "$found" -lt 64 ] || die PROCESS_LIMIT
        done
        [ "$found" -gt 0 ] || die NO_LIVE_PACKAGE_PROCESS
        emit result CAPTURED
        ;;
    cleanup)
        fixture_ok || die FIXTURE_INVALID
        # No recursive deletion or unmount in the live namespace.
        [ ! -e "$base/view/relative" ] && [ ! -L "$base/view/relative" ] || die FIXTURE_VIEW_NOT_EMPTY
        rm "$base/active/relative" "$base/active/absolute" "$base/store/marker" &&
            rmdir "$base/active" "$base/store" "$base/view" "$base" || die CLEANUP_FAILED
        emit result CLEANED
        ;;
    *) die USAGE ;;
esac
