# CB-ROOT04 A–F — opt-in private root profile backend (alpha.4)

CB-ROOT03-BIND01-HF04 physically established isolated bind + native symlink
loading + writable probe config on Android 16, SELinux Enforcing. CB-ROOT04
implements the production-oriented backend, but **arbitrary real mods and
crash/update behavior still need physical qualification**. Do not treat the
previous one-probe proof or host tests as production admission.

## A — optional KernelSU module

Build the module with `python3 scripts/bridge/package_root04_module.py --output
CB-ROOT04-v0.1.0-alpha.4.zip`. Install it explicitly in KernelSU Manager and
follow the Manager's install/reboot instructions. The module provides only
root-owned code at `/data/adb/modules/cinderbox_companion_root04/bin/cbroot04`.
No boot service, auto-grant, SELinux policy, global remount or root shell
server. Module installation does not touch the game or create the library.
Removal does not delete the user's library. KernelSU BusyBox or system
`flock` is required; unavailable locking fails closed.

Companion's **Local Mods → Root profiles (optional)** action explicitly
requests root and submits a versioned bounded UTF-8 TSV plan through stdin.
No command is derived from mod names, no root scripts are executed from
Download, and UI composition does not request root.

### HF01 — mount namespace and app data isolation

Physical qualification found that the default Companion root shell refused
`APP_PARENT`, despite Termux root confirming the private directory was owned
by UID/GID 10269, mode 0771, and the correct app-data MCS label.
KernelSU's `su -M` successfully checked the backend, private directory and
stock Mods (same device/inode as ordinary Termux root). Companion therefore
uses the fixed `/system/bin/su -M -c` invocation for all root actions, without
automatic fallback or retries. This selects the initial root execution view
only; the module's separate exclusive app namespace, propagation,
mount-ID and outside-view checks remain unchanged. No module reinstall,
permissions repair or SELinux change is required for HF01.


### HF02 — Android descriptor lock compatibility

On the qualified phone, Android Toybox `flock -n 9` returned Bad file
descriptor; `flock -n 9 9>&9` succeeded. Toybox accepts only an FD, not a
path+command. Both system and KernelSU BusyBox lock executables now
explicitly inherit FD 9. The mutating namespace helpers also inherit it,
verify it refers to the root-owned operation lock, and verify the lock
before proceeding. No fallback to an unlocked operation or directory lock.
The module version is alpha.2; update the installed KernelSU module,
following its Manager activation/reboot instructions. Companion HF01 remains
compatible without an APK rebuild.

### HF03 — portable Android plan validation

The handset advanced beyond locking but the target Android awk interpreter
rejected the slash-delimited ancestor-path regex at `PLAN_ROWS`. Replace it
with literal component splitting and exact prefix membership. Duplicate IDs,
duplicate paths, malformed rows, and ancestor/descendant pairs are still
rejected (including reversed order). Distinct sibling names and dot-prefixed
folders remain valid. Module alpha.3 is cumulative and needs no Companion
APK rebuild. Failed plan attempts do not publish a generation or catalog.

### HF04 — activation guard visibility and transient launcher records

The physical alpha.3 preparation completed and the next launch reported
28 reused slots, zero imports, then `LAUNCH_RACE` and verified rollback
`NO_MOUNT`. The old combined guard did not identify the failing predicate.
Alpha.4 separately reports initial/final launcher record counts and
PID matches, and explicit errors for changed PID, activity, stock path,
stock inode, or covering mount. Only an incomplete launcher observation
can be retried (at most two additional observations, one second apart);
a non-launcher Activity, duplicate Activity/app records or mismatched PID
are terminal. Both original stock inode and complete covering mount
comparison remain mandatory immediately before bind. No root permission
policy change, automatic Play, global mount, or reimport is introduced.
A subsequent physical launch is required to prove the exact cause and
successful activation. Import performance/live progress remains separate.

## B — private library and permission policy

Stock source is exactly `/storage/emulated/0/StardewValley/desktop/Mods`.
The root-only catalog, baselines, operation lock and mount receipts are at
`/data/adb/cbroot04-v1`. Actual mods live under
`/data/user/0/com.game.cinderbox/files/cb-root04-v1/objects/<id-hash>/<slot>`.
Profile generations live under the same library in `profiles/<generation>/mods`.

- Stock files and directories are read only by this backend. No move, delete,
  chmod, chown, chcon, restorecon, or permission normalization of existing
  Mods, saves, app private parent, R3 fixture or an old private mod slot.
- Root creates its own metadata mode 0700/0600. New library and generation
  management directories are root-owned 0755, labeled with the exact MCS
  context of the existing Cinderbox files parent. Existing label, UID or
  inode drift is a refusal, not an instruction to repair the path.
- New mod directories and files are **owned by Cinderbox's actual UID/GID**.
  Directories have 0700; regular files 0600 (0700 if original owner execute
  bit was set). New files and directories get the existing app's exact MCS
  label; ownership, mode and label are verified per object. The mode policy
  is intentionally private, not a copy of the emulated FUSE permissions.
- No recursive chmod/chown/relabel; source scans reject symlinks, special
  files, control characters, traversal and nested mounts. The source snapshot
  is checked before/after copying. The app cannot write the management
  catalog or replace a slot root because its parent is root-owned.
- Root metadata and retained versions are never automatically deleted. A
  failed/imported stage may be retained but cannot replace current catalog
  entries until the whole profile is prepared. Free space is required for
  initial copies and retained update generations. Uninstalling Cinderbox or
  clearing its app data can delete its private library; back up data first.

## C — zero-copy profile generations

The picker uses existing logical mod profile membership (without calling
legacy physical profile switching). Required dependency closure is computed
using existing policy; missing, duplicate, overlapping or unsafe mod roots
are refused. Each selected mod is copied only on first import or a changed
source version; an ordinary switch reuses the same slot and builds a new
directory containing only absolute, non-hidden symlinks. Hash-based link
names avoid dot folder states and colliding nested mod names. Physical
category/leaf names are not preserved in the deployed root view; mods
assuming particular sibling names need separate compatibility testing.
The native profile manager and ordinary Cinderbox launch remain stock-mode
operations. No persistent claim is made for physical dot toggles.

## D — automatic pre-Play activation

Choose root profile and **Launch root profile** with Cinderbox fully stopped.
The backend stages the generation, starts the actual launcher, verifies
the exact live activity record, PID start tick, UID, MCS, isolated mount
namespace and non-shared covering mount, and binds the generation over
stock Mods in that namespace alone. It verifies source/target inode and
mount ID, then checks the operator's outside namespace still sees its
original Mods root. **Do not press Play until READY** (Companion reports
success; return to Companion to check if the toast is missed). It never
automatically invokes Play or hooks the original APK.

Direct launcher icon use is not intercepted. Closing Cinderbox normally
discards its isolated namespace; another launch through Companion is
required to re-activate a root profile. No boot-time or global mount.

## E — writable files and safe updates

Writable data/config/cache in each private mod slot are shared across root
profiles. Mod data is not automatically synced back into the stock library.
Ordinary profile launches compare the source manifest hash, avoiding full
asset-tree scans. A changed source manifest blocks launch until explicit
**Refresh private library**. Refresh also detects asset-only changes where
the manifest is unchanged by hashing the selected mods. Updates use a
three-way comparison of import baseline, live private data and new source.
Local changes including files created/deleted and caches survive when the
upstream has not changed the same content; upstream changes are incorporated
when the private copy is unchanged. Divergent changes to the same path
conflict and prevent the catalog publication. Prior slots are retained;
all successful per-mod updates are committed by one atomic catalog rename
after the generation is staged. Files inside the new slot retain app access
but are not allowed to inherit root/SUID/world-write permissions. Root Mods
management directory itself is intentionally not app-writable.

## F — rollback / recovery / update handling

Journal is root-only and written before bind; it records boot, PID/start,
namespace, UID, generation and original/source inode, then records mount ID
after verification. Kernel locking serializes operations. Abrupt process
death releases the lock; partial stages/old catalog generations remain safely
retained. A stale receipt is only retired after boot changes or its entire
namespace is confirmed gone. Explicit **Stop / recover root session** may
stop the correlated game; save and exit first. It verifies mount ownership
before stopping, unmounts only that exact mount, and verifies the original
inode. Unknown mounts/identities are retained; no lazy/force unmount, reboot,
or systemwide mount change. Activation failure attempts the same recovery.

The exact installed APK SHA verified in CB-ROOT03 is pinned. A new APK
blocks root preparation/launch without changing existing data or root
permissions; recovery remains available and ordinary Cinderbox is unmodified.
New releases require a reviewed qualified fingerprint/module update, not
a blind override. A changed app UID/MCS or replaced library is refused.

## Device acceptance after hosted compilation

1. Install the module and the normal signed Companion debug APK (do not
   uninstall Cinderbox). Check root status explicitly. Stop Cinderbox.
2. Select a small existing profile, Prepare, and verify original stock
   Mods visibility, ownership and mode are unchanged. Before a root test,
   back up any save or data needed for gameplay.
3. Launch that root profile and wait READY. Use a small set of mods at the
   title screen; verify SMAPI sees exactly the desired mods and configs can
   be written. Exit normally. Root status/recover, verify stock Mods.
4. Switch to another profile and verify shared mod slots are reused without
   copying, then test config/data create, rename, delete and persistence.
5. Refresh updated source mods; test both non-conflicting data preservation
   and conflicts leaving the catalog unchanged; verify crash/reboot and
   changed APK refusal. Do not deliberately crash while writing a game save.
6. Review device evidence before larger library migration or declaring
   production admission. The original stock library remains available.

Commands for explicit diagnostics (root module installed):
```sh
su -c '/system/bin/sh /data/adb/modules/cinderbox_companion_root04/bin/cbroot04 status'
su -c '/system/bin/sh /data/adb/modules/cinderbox_companion_root04/bin/cbroot04 recover'
```
The second command can stop a verified Cinderbox root session; exit gameplay
first. No cleanup command ever changes existing file ownership or labels.
