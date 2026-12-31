#!/system/bin/sh
# Read-only device probe: run via su on the device with main Cinderbox running.
[ "$(id -u)" = 0 ] || { echo "Root required to inspect app namespace"; exit 2; }
package=com.game.cinderbox
pm path "$package" || exit 2
dumpsys package "$package" | grep -E 'versionName=|versionCode=|userId=' | head -10
echo "Root namespace: $(readlink /proc/self/ns/mnt)"
echo "Candidate base:"
ls -ldZ /data/local/tmp /storage/emulated/0/StardewValley/desktop/Mods 2>/dev/null
found=0
for proc in /proc/[0-9]*; do
  [ -r "$proc/cmdline" ] || continue
  name=$(tr '\000' '\n' < "$proc/cmdline" 2>/dev/null | head -1)
  case "$name" in
    "$package"|"$package":*)
      found=1
      echo "Process ${proc##*/}: $name"
      grep -E '^(Uid|Gid):' "$proc/status" 2>/dev/null
      cat "$proc/attr/current" 2>/dev/null; echo
      readlink "$proc/ns/mnt" 2>/dev/null
      grep -E '/storage/emulated|/mnt/user/|/data/local/tmp|StardewValley' "$proc/mountinfo" 2>/dev/null | head -40
      ;;
  esac
done
[ "$found" = 1 ] || { echo "No live Cinderbox process; start the app and repeat"; exit 3; }
echo "Read-only evidence only; app-context access and safe mount qualification remain unproven."
