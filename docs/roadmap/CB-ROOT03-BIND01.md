# CB-ROOT03-BIND01 — isolated bind qualification

Prerequisite: existing successful labeled user-0 ROOT02 R3 kit, fixture and installed probe. Do not clean up R3 yet. Android root and SELinux Enforcing are required. No modified APK, SMAPI fork, LSPosed hooks, boot scripts, or persistent mounts are installed.

1. Force-stop Cinderbox. Open only its launcher (do not press Play). Return to Termux.
2. Run `python3 /sdcard/Download/CB-ROOT03-BIND01.pyz inspect`. This performs a read-only preflight. If refused, send the generated receipts; do not bypass the constraints.
3. If preflight passes, run `python3 /sdcard/Download/CB-ROOT03-BIND01.pyz test`. Type TEST. Once the mount is ACTIVE, switch to Cinderbox, press Play, and wait for the game title screen only. Never load a save. Return to Termux and press Enter within five minutes.
4. The root command captures the existing managed probe report and R3 fingerprint, force-stops Cinderbox, unmounts its exact temporary bind, verifies the original directory inode, and removes its own synthetic source only. Send the new evidence zip, even on failure. The real Mods directory is never moved, written, or deleted by the test.

If several qualified kits exist, specify `--kit /sdcard/Download/<kit-dir>` before the action. The kit must contain session.json, prepare.tsv, first.tsv, first.log, second.tsv and second.log. The tool does not rerun R3 or extract another probe.

The mount is allowed only inside a non-init Cinderbox-exclusive mount namespace with a non-shared covering mount; target must be the canonical stock desktop Mods directory and cannot have any existing or nested mount. All unrelated mods are temporarily hidden in that namespace, not changed. The synthetic mount contains a single absolute link to the existing app-private fixture. The absolute link is necessary because R3's relative link would resolve differently under the mounted path. No global remounts, relaxation of SELinux, or forced/lazy unmounts.

The result proves only one isolated, temporary bind and linked probe load if all evidence correlates. It does not establish persistent boot-time mounts, launch automation, performance, profile switching, arbitrary mod compatibility, or production admission. If cleanup cannot prove ownership it refuses to remove the unknown mount; report the receipt and stop Cinderbox. On interruption the root shell attempts rollback; a hard kill/power loss can prevent scratch cleanup, and a namespace-holder surviving a hard kill can retain the temporary view until it exits.
