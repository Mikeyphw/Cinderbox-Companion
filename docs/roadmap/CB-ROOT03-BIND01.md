# CB-ROOT03-BIND01 — isolated bind qualification

Prerequisite: existing successful labeled user-0 ROOT02 R3 kit, fixture and installed probe. Do not clean up R3 yet. Android root and SELinux Enforcing are required. No modified APK, SMAPI fork, LSPosed hooks, boot scripts, or persistent mounts are installed.

1. Force-stop Cinderbox. Open only its launcher (do not press Play). Return to Termux.
2. Run `python3 /sdcard/Download/CB-ROOT03-BIND01-HF04.pyz inspect`. This performs a read-only preflight. If refused, send the generated receipts; do not bypass the constraints.
3. If preflight passes, run `python3 /sdcard/Download/CB-ROOT03-BIND01-HF04.pyz test`. Type TEST. Once the mount is ACTIVE, switch to Cinderbox, press Play, and wait for the game title screen only. Never load a save. The root shell auto-detects the current process probe report and closes Cinderbox; no Enter key is needed. Return to Termux after it closes. The deadline is five minutes.
4. The root command captures the existing managed probe report and R3 fingerprint, force-stops Cinderbox, unmounts its exact temporary bind, verifies the original directory inode, and removes its own synthetic source only. Send the new evidence zip, even on failure. The real Mods directory is never moved, written, or deleted by the test.

If several qualified kits exist, specify `--kit /sdcard/Download/<kit-dir>` before the action. The kit must contain session.json, prepare.tsv, first.tsv, first.log, second.tsv and second.log. The tool does not rerun R3 or extract another probe.

The mount is allowed only inside a non-init Cinderbox-exclusive mount namespace with a non-shared covering mount; target must be the canonical stock desktop Mods directory and cannot have any existing or nested mount. All unrelated mods are temporarily hidden in that namespace, not changed. The synthetic mount contains a single absolute link to a disposable verified app-private copy of the probe store; the original R3 fixture remains immutable. The absolute link is necessary because R3's relative link would resolve differently under the mounted path. No global remounts, relaxation of SELinux, or forced/lazy unmounts.

The result proves only one isolated, temporary bind and linked probe load if all evidence correlates. It does not establish persistent boot-time mounts, launch automation, performance, profile switching, arbitrary mod compatibility, or production admission. If cleanup cannot prove ownership it refuses to remove the unknown mount; report the receipt and stop Cinderbox. On interruption the root shell attempts rollback; a hard kill/power loss can prevent scratch cleanup, and a namespace-holder surviving a hard kill can retain the temporary view until it exits.

## HF01 — intact R3 fixture across device reboot

Historical R3 proofs remain strict within their original boot. A new boot may
reuse that exact APK, fixture, token, package, user, UID, SDK, enforcing mode
and link labels. Process start ticks are boot-relative; compare them to R3
only when boot IDs match. Pin the new boot in the root shell before mount and
require every current receipt to match it; still require the same live PID,
start tick and namespace from launcher through managed report. A new boot
does not waive any mount, label, managed identity or rollback constraint.
The evidence ZIP includes exact historical and current identity fields and
failure text; a changed APK or fixture is not automatically accepted.

## HF02 — Android 16 launcher-only activity parsing

Physical diagnostics show identical activity dumps inside and outside the
Cinderbox namespace: a single launcher history record belongs to the captured
PID, while older MainActivity records occur only as orientation source
references. The previous broad grep incorrectly treated those stale references
as active. The new guard accepts exactly one package Hist record of the
launcher component for user 0, with its app ProcessRecord bound to the expected
PID and UID. Any actual additional package activity, absent app record,
wrong PID/UID, or unrecognized component remains a refusal. The detector
runs twice before mount and records non-sensitive counts, not full dumps.

## HF03 — terminal-independent probe capture

Physical HF02 evidence proves the isolated FUSE-covered Mods path could be
bound to the private source, the linked fixture resolved to the expected
store inode, and rollback restored the original Mods inode. The test stopped
at mksh read/select EINTR before obtaining the managed report. HF03 removes
terminal stdin after confirmation and polls the existing probe log for the
exact token, current PID, start tick and namespace, with a five-minute
monotonic deadline. A pre-existing current-process report blocks the mount;
the Python assessor still independently verifies the complete managed report
and rollback. On success or timeout the root shell stops the package and
restores the original view. Namespace enumeration now reads namespace IDs
first to avoid expensive command-line forks for unrelated processes.

## HF04 — SMAPI config write compatibility

The physical HF03 log proves the bound linked mod was discovered and loaded
as the only mod. Entry failed because SMAPI ReadConfig writes its default
configuration even when a config exists. R3's config is intentionally
root-owned 0444. Do not alter that qualified fixture. HF04 creates a disposable
store with the four exact original synthetic files, verifies hashes, labels
all new objects with the parent MCS, and makes only the disposable config
app UID-owned 0644. The source Mods directory contains one absolute symlink
to the disposable store. Post-capture validates the immutable clone payload,
configuration inode/ownership/label, and original R3 fingerprint; then removes
only the exact synthetic files/directories after rollback. This qualifies
a writable probe config only, not arbitrary mod writes or production admission.

## Physical HF04 qualification — PASS (2027-01-01)

The operator supplied the completed HF04 before/capture/assessment receipts.
The assessment was independently reproduced against the previously reviewed
R3 identity. The device was Android 16, SELinux Enforcing, with unchanged
installed APK hash and pinned SMAPI 4.5.2.5 MVID. R3's original boot differed
from the current boot; its fingerprint and all five app MCS link labels
remained unchanged.

- Launcher activity/PID correlation and isolated non-init namespace: PASS.
- Non-shared covering FUSE mount and no pre-existing/nested target mounts: PASS.
- Actual mount, source, linked disposable store and config inode identities: PASS.
- Exact disposable probe payload before launch and immutable payload after: PASS.
- SMAPI loaded and initialized the linked probe; the original stock Mods path
  was retained, and its GameLaunched report correlated PID, start, namespace,
  UID/EUID, SELinux context and pinned runtime. All 11 R3 findings PASS.
- Disposable app-owned config compatibility: PASS (Entry completed and
  GameLaunched report emitted through the linked path).
- Original R3 fixture and real Mods inode restored/unchanged; cleanup COMPLETE.
- Result: ISOLATED_BIND_LINKED_MOD_LOADING_PROVEN.

This qualifies the isolated bind + linked probe + writable config on this
device. It does not qualify a persistent mount, boot integration, general
mod data writes, multi-profile activation, arbitrary mod compatibility,
or production deployment. Native Mods-path redirection remains unproven and
is not necessary for the proven bind route. Keep production admission false.

Next: CB-ROOT04 should specify a versioned root backend protocol, profile
generation/ownership, app-private library staging/import, immutable mount
receipts and fail-closed launch/rollback. Qualification must cover arbitrary
mod write patterns (create, rename, delete and config persistence), profile
switches across launches, update detection and global namespace isolation before
any migration of real Mods. The synthetic R3 fixture need not be repeated.
