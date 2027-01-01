#!/system/bin/sh
# Test-only root operations. Game must be stopped for stage and cleanup.
set -u
die() { printf 'CB_ROOT02\terror\t%s\n' "$1"; exit 2; }
emit() { printf 'CB_ROOT02\t%s\t%s\n' "$1" "$2"; }
[ "$(id -u)" = 0 ] || die ROOT_REQUIRED
[ "$#" -ge 2 ] && [ "$#" -le 3 ] || die USAGE
action=$1 token=$2 user=${3:-0}
case "$action" in capture-create|stage|capture-verify|cleanup) ;; *) die USAGE ;; esac
[ "${#token}" = 32 ] || die INVALID_TOKEN
case "$token" in *[!0123456789abcdef]*) die INVALID_TOKEN ;; esac
case "$user" in ''|*[!0-9]*) die INVALID_USER ;; esac
[ "${#user}" -le 5 ] || die INVALID_USER
pkg=com.game.cinderbox
files=/data/user/$user/$pkg/files
base=$files/cb-root02-$token
marker=CB_ROOT02:$token
uid=$(pm list packages -U --user "$user" "$pkg" 2>/dev/null | awk -v p="package:$pkg" '$1==p && $2~/^uid:[0-9]+$/ {sub(/^uid:/,"",$2);print $2}')
case "$uid" in ''|*[!0-9]*) die PACKAGE_UID_UNAVAILABLE ;; esac
[ "$uid" -ge 10000 ] && [ "$((uid / 100000))" = "$user" ] || die WRONG_UID
emit protocol 2
emit phase "$action"
emit token "$token"
emit package "$pkg"
emit user "$user"
emit uid "$uid"
emit sdk "$(getprop ro.build.version.sdk)"
emit selinux "$(getenforce)"
emit root_namespace "$(readlink /proc/self/ns/mnt)"
apk_paths=$(pm path --user "$user" "$pkg") || die APK_PATH
oldifs=$IFS
IFS='
'
count=0
for line in $apk_paths; do
    case "$line" in package:/*/*.apk) ;; *) die APK_PATH ;; esac
    hash=$(sha256sum "${line#package:}" | awk '{print $1}')
    [ "${#hash}" = 64 ] && printf '%s\n' "$hash" | grep -Eq '^[0-9a-f]+$' || die APK_HASH
    emit apk_sha256 "$hash"
    count=$((count+1))
    [ "$count" -le 64 ] || die APK_LIMIT
done
IFS=$oldifs
[ "$count" -gt 0 ] || die APK_PATH
# Never follow a link below the existing, app-owned files directory. Android
# /data/user/0 itself may be an alias; the actual canonical parent is retained.
plain_dir() { [ -d "$1" ] && [ ! -L "$1" ] && [ "$(stat -c %u "$1")" = "$uid" ]; }
plain_file() { [ -f "$1" ] && [ ! -L "$1" ] && [ "$(stat -c %u "$1")" = "$uid" ] && [ "$(stat -c %s "$1")" = "$((${#marker}+1))" ]; }
valid_link() { [ -L "$1" ] && [ "$(readlink "$1")" = "$2" ]; }
plain_dir "$files" || die FILES_UNAVAILABLE
canonical=$(readlink -f "$files") || die FILES_CANONICAL
[ -n "$canonical" ] || die FILES_CANONICAL
for f in "$base" "$base/store" "$base/active" "$base/root"; do
    plain_dir "$f" || die FIXTURE_INVALID
    [ "$(readlink -f "$f")" = "$canonical${f#"$files"}" ] || die FIXTURE_ALIAS
done
plain_file "$base/store/marker" && [ "$(cat "$base/store/marker")" = "$marker" ] || die MARKER_INVALID
valid_link "$base/active/relative" ../store && valid_link "$base/active/absolute" "$base/store" || die APP_LINK_INVALID
exact_names() { [ "$(LC_ALL=C ls -A1 "$1" | LC_ALL=C sort)" = "$2" ]; }
exact_names "$base" "active
root
store" && exact_names "$base/store" marker && exact_names "$base/active" "absolute
relative" || die UNEXPECTED_FIXTURE_CONTENTS
gid=$(stat -c %g "$base/store/marker")
case "$gid" in ''|*[!0-9]*) die GID_INVALID ;; esac
# Report real process UID and identity without joining or modifying namespaces.
sample() {
    found=0
    for proc in /proc/[0-9]*; do
        [ -r "$proc/status" ] || continue
        ids=$(awk '/^Uid:/ {print $2 ":" $3}' "$proc/status" 2>/dev/null)
        case "$action:$ids" in stage:"$uid":*|stage:*:"$uid"|cleanup:"$uid":*|cleanup:*:"$uid") die PACKAGE_STILL_RUNNING ;; esac
        [ "$ids" = "$uid:$uid" ] || continue
        found=$((found+1))
        [ "$found" -le 64 ] || die PROCESS_LIMIT
        [ "$action" != stage ] && [ "$action" != cleanup ] || die PACKAGE_STILL_RUNNING
        start=$(sed 's/^.*) //' "$proc/stat" 2>/dev/null | awk '{print $20}')
        ns=$(readlink "$proc/ns/mnt" 2>/dev/null) || continue
        ctx=$(tr -d '\000\r\n' < "$proc/attr/current" 2>/dev/null) || continue
        [ "${#ctx}" -ge 1 ] && [ "${#ctx}" -le 256 ] && printf '%s\n' "$ctx" | LC_ALL=C grep -Eq '^[A-Za-z0-9_:,.-]+$' || continue
        [ "$(sed 's/^.*) //' "$proc/stat" 2>/dev/null | awk '{print $20}')" = "$start" ] && [ "$(readlink "$proc/ns/mnt" 2>/dev/null)" = "$ns" ] || continue
        printf 'CB_ROOT02\tprocess\t%s\t%s\t%s\t%s\n' "${proc##*/}" "$start" "$ns" "$ctx"
    done
    case "$action" in capture-create|capture-verify) [ "$found" -gt 0 ] || die NO_LIVE_PROCESS ;; esac
}
metadata() {
    name=$1 path=$2
    ids=$(stat -c '%u:%g' "$path") || die META_STAT
    label=$(ls -Zd "$path" 2>/dev/null | awk '{for(i=1;i<=NF;i++) if($i~/^[A-Za-z0-9_]+:object_r:[A-Za-z0-9_]+:/){print $i;exit}}')
    [ -n "$label" ] || label=UNAVAILABLE
    printf 'CB_ROOT02\tmeta\t%s\t%s\t%s\n' "$name" "$ids" "$label"
}
root_entries() {
    exact_names "$base/root" "absolute
marker
relative" &&
    plain_file "$base/root/marker" && [ "$(cat "$base/root/marker")" = "$marker" ] &&
    valid_link "$base/root/relative" ../store && valid_link "$base/root/absolute" "$base/store"
}
sample
case "$action" in
    capture-create)
        exact_names "$base/root" "" || die ROOT_FIXTURE_EXISTS
        metadata app_marker "$base/store/marker"
        metadata app_relative "$base/active/relative"
        metadata app_absolute "$base/active/absolute"
        emit result CAPTURED ;;
    stage)
        exact_names "$base/root" "" || die ROOT_FIXTURE_EXISTS
        # Refuse existing names, including dangling symlinks. Only the app-created
        # scratch root directory is populated; no chmod/chown on existing app data.
        for n in marker relative absolute; do
            [ ! -e "$base/root/$n" ] && [ ! -L "$base/root/$n" ] || die ROOT_FIXTURE_EXISTS
        done
        umask 077
        (set -C; printf '%s\n' "$marker" > "$base/root/marker") || die ROOT_MARKER_CREATE
        chown "$uid:$gid" "$base/root/marker" || die ROOT_MARKER_OWNER
        ln -s ../store "$base/root/relative" && ln -s "$base/store" "$base/root/absolute" || die ROOT_LINK_CREATE
        chown -h "$uid:$gid" "$base/root/relative" "$base/root/absolute" || die ROOT_LINK_OWNER
        # Observe inherited labels; no chcon, restorecon, policy change or mount.
        root_entries || die ROOT_FIXTURE_INVALID
        metadata app_marker "$base/store/marker"
        metadata app_relative "$base/active/relative"
        metadata app_absolute "$base/active/absolute"
        metadata root_marker "$base/root/marker"
        metadata root_relative "$base/root/relative"
        metadata root_absolute "$base/root/absolute"
        emit result STAGED ;;
    capture-verify)
        root_entries || die ROOT_FIXTURE_INVALID
        metadata app_marker "$base/store/marker"
        metadata app_relative "$base/active/relative"
        metadata app_absolute "$base/active/absolute"
        metadata root_marker "$base/root/marker"
        metadata root_relative "$base/root/relative"
        metadata root_absolute "$base/root/absolute"
        emit result CAPTURED ;;
    cleanup)
        root_entries || die ROOT_FIXTURE_INVALID
        # Only exact verified names; no recursive deletion.
        rm "$base/root/relative" "$base/root/absolute" "$base/root/marker" "$base/active/relative" "$base/active/absolute" "$base/store/marker" &&
        rmdir "$base/root" "$base/active" "$base/store" "$base" || die CLEANUP_FAILED
        emit result CLEANED ;;
    *) die USAGE ;;
esac
