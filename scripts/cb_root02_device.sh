#!/system/bin/sh
# Explicit device-owner test. No changes to the real Mods path or mount namespace.
set -eu
die() { printf 'CB_ROOT02\terror\t%s\n' "$1"; exit 2; }
emit() { printf 'CB_ROOT02\t%s\t%s\n' "$1" "$2"; }
[ "$(id -u)" = 0 ] || die ROOT_REQUIRED
[ "$#" -ge 3 ] || die USAGE
phase=$1 token=$2 user=$3
[ "${#token}" = 32 ] || die TOKEN
case "$token" in *[!0123456789abcdef]*) die TOKEN;; esac
case "$user" in ''|*[!0-9]*) die USER;; esac
[ "${#user}" -le 5 ] || die USER
package=com.game.cinderbox
parent=/data/user/$user/$package/files
base=$parent/cb-root02-$token
store=$base/store
marker=CB_ROOT02:$token
valid_digest() { printf '%s\n' "$1" | grep -Eq '^[0-9a-f]{64}$'; }
valid_ns() { printf '%s\n' "$1" | grep -Eq '^mnt:\[[0-9]+\]$'; }
# Android toybox grep rejects repetition bounds above its supported limit.
# A shell length check and ASCII allowlist avoid regex implementation limits.
valid_context() {
    [ "${#1}" -le 256 ] || return 1
    case "$1" in ''|*[!A-Za-z0-9_:,.-]*) return 1;; esac
    return 0
}
uid=$(pm list packages -U --user "$user" "$package" | awk -v p="package:$package" '$1==p && $2~/^uid:[0-9]+$/ {sub(/^uid:/,"",$2);print $2}')
case "$uid" in ''|*[!0-9]*) die PACKAGE_UID;; esac
[ "$uid" -ge 10000 ] && [ "$((uid/100000))" = "$user" ] || die PACKAGE_UID
canonical=$(readlink -f "$parent") || die PRIVATE_PATH
case "$canonical" in "$parent") ;; /data/data/com.game.cinderbox/files) [ "$user" = 0 ] || die PRIVATE_ALIAS;; *) die PRIVATE_ALIAS;; esac
[ -d "$parent" ] && [ ! -L "$parent" ] && [ "$(stat -c %u "$parent")" = "$uid" ] || die PRIVATE_PARENT
sdk=$(getprop ro.build.version.sdk); case "$sdk" in ''|*[!0-9]*) die SDK;; esac
selinux=$(getenforce); case "$selinux" in Enforcing|Permissive|Disabled) ;; *) die SELINUX;; esac
boot=$(cat /proc/sys/kernel/random/boot_id) || die BOOT
printf '%s\n' "$boot" | grep -Eq '^[0-9a-f-]{36}$' || die BOOT
emit protocol 2; emit phase "$phase"; emit token "$token"; emit package "$package"
emit user "$user"; emit uid "$uid"; emit sdk "$sdk"; emit selinux "$selinux"; emit boot "$boot"
apk_paths=$(pm path --user "$user" "$package") || die APK_PATH
[ -n "$apk_paths" ] || die APK_PATH
oldifs=$IFS; IFS='
'
count=0
for line in $apk_paths; do
    case "$line" in package:/*/*.apk) ;; *) die APK_PATH;; esac
    hash=$(sha256sum "${line#package:}" | awk '{print $1}') || die APK_HASH
    valid_digest "$hash" || die APK_HASH
    emit apk_sha256 "$hash"; count=$((count+1)); [ "$count" -le 64 ] || die APK_LIMIT
done
IFS=$oldifs
[ "$count" -gt 0 ] || die APK_PATH
# Refuse mutating the scratch while the package UID is live, not just a guessed PID.
stopped() {
    for proc in /proc/[0-9]*; do
        [ -r "$proc/status" ] || continue
        who=$(awk '/^Uid:/ {print $2 ":" $3}' "$proc/status" 2>/dev/null || :)
        [ "$who" != "$uid:$uid" ] || die STOP_CINDERBOX_FIRST
    done
}
plain_dir() { [ -d "$1" ] && [ ! -L "$1" ] && [ "$(stat -c %u "$1")" = "$2" ]; }
plain_file() { [ -f "$1" ] && [ ! -L "$1" ] && [ "$(stat -c %u "$1")" = "$2" ]; }
same_link() { [ -L "$1" ] && [ "$(readlink "$1")" = "$2" ] && [ "$(stat -c %u "$1")" = "$3" ]; }
# No recursive deletion or arbitrary path input. Check exact expected layout and
# content before capture or cleanup; root-owned base and links are not app-writable.
fixture_ok() {
    plain_dir "$base" 0 && [ "$(readlink -f "$base")" = "$canonical/cb-root02-$token" ] &&
    plain_dir "$store" 0 && plain_dir "$base/active" 0 && plain_dir "$base/mods" 0 &&
    plain_file "$store/marker" 0 && [ "$(stat -c %s "$store/marker")" = 43 ] &&
    [ "$(cat "$store/marker")" = "$marker" ] &&
    plain_file "$store/CinderboxRootProbe02.dll" 0 && plain_file "$store/manifest.json" 0 && plain_file "$store/config.json" 0 &&
    [ "$(cat "$store/config.json")" = "{\"Token\":\"$token\"}" ] &&
    same_link "$base/active/root-relative" ../store 0 &&
    same_link "$base/active/root-absolute" "$store" 0 &&
    same_link "$base/active/uid-relative" ../store "$uid" &&
    same_link "$base/active/uid-absolute" "$store" "$uid" &&
    same_link "$base/mods/CinderboxRootProbe02" ../store "$uid" &&
    [ "$(ls -A "$base" | wc -l)" -eq 3 ] &&
    [ "$(ls -A "$store" | wc -l)" -eq 4 ] &&
    [ "$(ls -A "$base/active" | wc -l)" -eq 4 ] &&
    [ "$(ls -A "$base/mods" | wc -l)" -eq 1 ]
}
fingerprint() {
    # lstat identities, exact symlink targets and contents, all bounded names.
    details=$(
        for p in "$base" "$store" "$base/active" "$base/mods" "$store/marker" "$store/CinderboxRootProbe02.dll" "$store/manifest.json" "$store/config.json" "$base/active/root-relative" "$base/active/root-absolute" "$base/active/uid-relative" "$base/active/uid-absolute" "$base/mods/CinderboxRootProbe02"; do
            stat -c '%d:%i:%u:%g:%a' "$p" || exit 1
            ls -Zd "$p" || exit 1
            if [ -L "$p" ]; then readlink "$p" || exit 1; fi
        done
        sha256sum "$store/marker" "$store/CinderboxRootProbe02.dll" "$store/manifest.json" "$store/config.json" || exit 1
    ) || return 1
    printf '%s\n' "$details" | sha256sum | awk '{print $1}'
}
verify_payload() {
    [ "$#" = 2 ] || die PAYLOAD_ARGS
    dllhash=$1; manifesthash=$2
    valid_digest "$dllhash" && valid_digest "$manifesthash" || die PAYLOAD_DIGEST
    command -v write_embedded_payload >/dev/null 2>&1 || die USE_VERIFIED_RUNNER
}
snapshot() { fixture_ok || die FIXTURE_INVALID; fp=$(fingerprint) || die FINGERPRINT; valid_digest "$fp" || die FINGERPRINT; emit fixture_sha256 "$fp"; }
case "$phase" in
    prepare)
        [ "$#" = 5 ] || die USAGE
        stopped; verify_payload "$4" "$5"
        umask 077
        mkdir "$base" || die FIXTURE_EXISTS_OR_DENIED
        # An interrupted create is retained for inspection, not blindly removed.
        mkdir "$store" "$base/active" "$base/mods" || die CREATE
        printf '%s\n' "$marker" > "$store/marker"
        write_embedded_payload "$store" || die PAYLOAD_WRITE
        [ "$(sha256sum "$store/CinderboxRootProbe02.dll" | awk '{print $1}')" = "$dllhash" ] &&
        [ "$(sha256sum "$store/manifest.json" | awk '{print $1}')" = "$manifesthash" ] || die COPY_HASH
        printf '{"Token":"%s"}\n' "$token" > "$store/config.json"
        ln -s ../store "$base/active/root-relative"
        ln -s "$store" "$base/active/root-absolute"
        ln -s ../store "$base/active/uid-relative"
        ln -s "$store" "$base/active/uid-absolute"
        ln -s ../store "$base/mods/CinderboxRootProbe02"
        chown -h "$uid:$uid" "$base/active/uid-relative" "$base/active/uid-absolute" "$base/mods/CinderboxRootProbe02"
        chmod 0444 "$store/marker" "$store/CinderboxRootProbe02.dll" "$store/manifest.json" "$store/config.json"
        chmod 0755 "$base" "$store" "$base/active" "$base/mods"
        snapshot
        emit result PREPARED ;;
    capture)
        [ "$#" = 3 ] || die USAGE
        snapshot
        count=0
        for proc in /proc/[0-9]*; do
            [ -r "$proc/status" ] || continue
            who=$(awk '/^Uid:/ {print $2 ":" $3}' "$proc/status" 2>/dev/null || :)
            [ "$who" = "$uid:$uid" ] || continue
            pid=${proc##*/}
            start=$(sed 's/^.*) //' "$proc/stat" 2>/dev/null | awk '{print $20}')
            ns=$(readlink "$proc/ns/mnt" 2>/dev/null) || continue
            context=$(tr -d '\000\r\n' < "$proc/attr/current" 2>/dev/null) || continue
            case "$start" in ''|*[!0-9]*) continue;; esac
            valid_ns "$ns" && valid_context "$context" || continue
            [ "$(sed 's/^.*) //' "$proc/stat" 2>/dev/null | awk '{print $20}')" = "$start" ] &&
            [ "$(readlink "$proc/ns/mnt" 2>/dev/null)" = "$ns" ] || continue
            printf 'CB_ROOT02\tprocess\t%s\t%s\t%s\t%s\n' "$pid" "$start" "$ns" "$context"
            count=$((count+1)); [ "$count" -le 64 ] || die PROCESS_LIMIT
        done
        [ "$count" -gt 0 ] || die NO_APP_PROCESS
        fixture_ok && [ "$(fingerprint)" = "$fp" ] || die FIXTURE_CHANGED_DURING_CAPTURE
        emit result CAPTURED ;;
    cleanup)
        [ "$#" = 4 ] || die USAGE
        stopped
        valid_digest "$4" || die EXPECTED_FINGERPRINT
        snapshot; [ "$fp" = "$4" ] || die FIXTURE_CHANGED
        # Exact names only; never delete a real Mods directory or follow a link.
        rm "$base/active/root-relative" "$base/active/root-absolute" "$base/active/uid-relative" "$base/active/uid-absolute" "$base/mods/CinderboxRootProbe02"
        rm "$store/marker" "$store/CinderboxRootProbe02.dll" "$store/manifest.json" "$store/config.json"
        rmdir "$store" "$base/active" "$base/mods" "$base"
        emit result CLEANED ;;
    *) die USAGE ;;
esac
