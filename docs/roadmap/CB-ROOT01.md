# CB-ROOT01 — Physical POSIX and mount-namespace qualification

This is an opt-in instrumented feasibility experiment, not a KernelSU/LSPosed
module. It does NOT remap Cinderbox's Mods, patch its APK, change its UID or
SELinux labels, make SELinux permissive, install persistent mounts, or alter the
rootless Companion backend. Do not run on another person's device.

## What is measured

1. Root records the exact installed package UID, Android SDK, SELinux mode,
   mount namespace and hashes of every installed Cinderbox APK/split.
2. Root creates a random temporary fixture under `/data/local/tmp`, with a
   non-secret public challenge, relative and absolute symlinks and a private
   bind target. Only the newly created fixture is made readable/traversable.
   A bind is attempted in a detached private mount namespace; its cleanup
   and isolation are checked. Root's successful access is not app access.
3. A standalone opt-in SMAPI mod runs **inside the actual game process**, not
   via Binder, root, run-as or another helper process. It checks direct reading,
   relative/absolute symlink traversal and link identity. It logs PID, real and
   effective UID, process start tick, SELinux context and mount namespace. It
   also attempts a separate disposable POSIX fixture in the existing Cinderbox
   app-private cache (if accessible) and cleans only that fixture. That tests
   filesystem capability, not whether cache is suitable for durable storage.
4. While the same Cinderbox process is still alive, root captures matching-UID
   process identities, the covering candidate/Mods filesystem and read-only
   visibility of the fixture in the process mount namespace. `nsenter` is used
   solely to **read**, and remains root-context evidence. No mount is installed
   in the app's namespace.
5. An offline assessor correlates the two independent identity observations
   and challenge, checks the installed APK fingerprints before and after, and
   classifies the result. Missing identity evidence is inconclusive, never a
   successful qualification. It always reports app-context bind visibility
   and production mount admission as false until a separate experiment proves
   them. This is operator-collected diagnostic evidence, not hardware-backed
   attestation.

## Android 16 / Termux execution

Obtain the **cb-root01-qualification-kit** artifact from the exact-source
CB-ROOT01 workflow. It contains a standalone SMAPI archive, scripts,
SOURCE_COMMIT and SHA256SUMS. Extract it to an ordinary directory under
Download. Confirm its source and checksums before running anything with root:

```sh
KIT=/sdcard/Download/cb-root01-qualification-kit
cd "$KIT" && sha256sum -c SHA256SUMS
```

On a device you control, if original Cinderbox (package com.game.cinderbox)
is installed for Android user 0, generate and retain a fresh test token:

```sh
TOKEN=$(python -c 'import secrets; print(secrets.token_hex(16))')
printf '%s\n' "$TOKEN" > "$KIT/token.txt"
su -c "/system/bin/sh '$KIT/cb_root01_device.sh' prepare '$TOKEN' 0" > "$KIT/prepare.tsv"
cat "$KIT/prepare.tsv"
```

Use the actual Android user ID instead of 0 if required. Stop if preparation
does not report PREPARED. It does not require Cinderbox to be running.
Install **CinderboxRootProbe-1.0.0.zip** via Companion's normal archive review,
with the game stopped. Enable this test mod in the active profile only. The
mod is idle by default (blank Token) and does not automatically run on ordinary
launches. In its installed `config.json`, set the Token field to the printed
32-character token (adjust the path to the actual installed folder):

```sh
TOKEN=$(cat "$KIT/token.txt")
MOD=/sdcard/StardewValley/desktop/Mods/CinderboxRootProbe
python -c 'import json,pathlib,sys; pathlib.Path(sys.argv[1]).write_text(json.dumps({"Token":sys.argv[2]}))' "$MOD/config.json" "$TOKEN"
```

Start original Cinderbox with SMAPI, and allow the game to reach the title
screen. The test emits one `CB_ROOT01_REPORT` line through SMAPI. Alternatively,
if the console bridge is already qualified, use `cb_root01_probe <token>`
with the default blank config. Do not run the same token multiple times.

Keep Cinderbox running while capturing the actual process. Capture the
report and clean up the root fixture:

```sh
TOKEN=$(cat "$KIT/token.txt")
su -c "/system/bin/sh '$KIT/cb_root01_device.sh' capture '$TOKEN' 0" > "$KIT/capture.tsv"
grep 'CB_ROOT01_REPORT ' /sdcard/StardewValley/desktop/ErrorLogs/SMAPI-latest.txt > "$KIT/probe.log"
su -c "/system/bin/sh '$KIT/cb_root01_device.sh' cleanup '$TOKEN' 0" > "$KIT/cleanup.tsv"
python "$KIT/cb_root01_assess.py" --prepare "$KIT/prepare.tsv" --capture "$KIT/capture.tsv" --log "$KIT/probe.log" --cleanup "$KIT/cleanup.tsv" > "$KIT/assessment.json"
cat "$KIT/assessment.json"
```

Use the same user ID across phases. If a root command fails, retain its output
and stop instead of blindly repeating against the same token. The root fixture
cleanup removes only known names (no recursive deletion). Unexpected residue,
an interrupted partial preparation or a failed private-cache cleanup requires
inspection of only the corresponding scratch path before retrying. Disable or
uninstall the temporary SMAPI probe after testing. Do not leave its token set.

Share `prepare.tsv`, `capture.tsv`, `probe.log`, `cleanup.tsv` and
`assessment.json`; the report does not contain APK contents, save contents,
network credentials or arbitrary process command lines. Use a fresh token for
each run. Root and managed read failures are useful evidence; do not force
permissions or disable SELinux to make the test pass.

## Interpreting results

- APP_POSIX_READ_AND_LINK_TRAVERSAL_PROVEN: real app reads and both link
  identities proved; if the detached bind and read-only namespace visibility
  are also positive and SELinux enforcing, design a separate CB-ROOT02
  controlled real-namespace fixture. Still not permission for persistent
  mount deployment.
- APP_CANDIDATE_NOT_ACCESSIBLE: do not mount it blindly. If the cache
  scratch passes, investigate a durable app-owned POSIX path separately.
- APP_SYMLINK_TRAVERSAL_NOT_PROVEN / APP_TRAVERSAL_PROVEN_LINK_IDENTITY_UNCONFIRMED:
  examine which direct/link result failed.
- INCONCLUSIVE: mismatched or missing identity, process exited/restarted,
  malformed evidence or incomplete phase; repeat the qualification with a
  fresh token, without changing device policy.

The alternate cache experiment does not move user mods and must not be used as
persistent storage. A positive test is specific to the captured APK set,
runtime/process identity and device policy. Physical evidence is required
before CB-ROOT02; hosted tests validate only the managed fixture, package and
offline assessor.

## HF01 follow-up

Android Toybox grep may reject repetition intervals above its implementation
limit. Context length is now checked explicitly before ASCII character
validation. Detached bind failures report a bounded stage code
(`isolated_bind_detail`) without transferring arbitrary root stderr. Existing
protocol-1 logs without the detail remain accepted. Physical retry demonstrated
private cache symlink support despite denied /data/local/tmp symlink traversal;
see CB-ROOT02 for the separate persistent files experiment.
