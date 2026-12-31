#!/system/bin/sh
# Opt-in isolated POSIX/link + bind-mount feasibility test; no game paths.
# Use root on the target device: su -c 'sh /path/to/cb_root_symlink_fixture.sh'
[ "$(id -u)" = 0 ] || { echo "ROOT_REQUIRED"; exit 2; }
command -v unshare >/dev/null 2>&1 || { echo "UNSHARE_UNAVAILABLE"; exit 3; }
parent_ns=$(readlink /proc/self/ns/mnt) || exit 3
[ -n "$parent_ns" ] || exit 3
# All mounts below must be private to the new process namespace. No live bind
# mount, permission relaxation, app hooks, or writes to Cinderbox data paths.
unshare -m /system/bin/sh -c '
parent_ns=$1
current_ns=$(readlink /proc/self/ns/mnt) || exit 4
[ -n "$current_ns" ] && [ "$current_ns" != "$parent_ns" ] || { echo "NAMESPACE_NOT_ISOLATED"; exit 4; }
mount --make-rprivate / || { echo "PRIVATE_PROPAGATION_FAILED"; exit 4; }
umask 077
base=$(mktemp -d /data/local/tmp/cb-symlink-fixture.XXXXXXXX) || exit 5
case "$base" in /data/local/tmp/cb-symlink-fixture.*) ;; *) exit 5 ;; esac
mounted=0
cleanup() {
    if [ "$mounted" = 1 ]; then
        umount "$base/view" || { echo "FIXTURE_UNMOUNT_FAILED"; return 1; }
        mounted=0
    fi
    rm -rf "$base"
}
trap cleanup EXIT
trap "exit 6" HUP INT TERM
mkdir -p "$base/store/Mod" "$base/active" "$base/view" || exit 5
printf "%s\n" "cinderbox-private-fixture" > "$base/store/Mod/marker" || exit 5
# Use an absolute POSIX link: a relative link from the mounted view would point
# at the wrong parent on a real deployment.
ln -s "$base/store/Mod" "$base/active/Mod" || { echo "SYMLINK_CREATION_FAILED"; exit 5; }
test -L "$base/active/Mod" && test "$(cat "$base/active/Mod/marker")" = cinderbox-private-fixture || exit 5
mount --bind "$base/active" "$base/view" || { echo "BIND_FAILED"; exit 5; }
mounted=1
test -L "$base/view/Mod" && test "$(cat "$base/view/Mod/marker")" = cinderbox-private-fixture || exit 5
echo "POSIX_SYMLINK_AND_PRIVATE_BIND_PASS_ROOT_CONTEXT_ONLY"
umount "$base/view" || exit 5
mounted=0
test ! -e "$base/view/Mod" || exit 5
cleanup || exit 5
trap - EXIT
echo "FIXTURE_CLEANED; CINDERBOX_APP_UID_ACCESS_UNPROVEN"
' cb-fixture "$parent_ns"
