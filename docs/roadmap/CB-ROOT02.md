# CB-ROOT01-HF01 + CB-ROOT02: persistent private POSIX qualification

Physical ROOT01 retry showed Android 16, enforcing SELinux, F2FS candidate and FUSE Mods, verified game UID/process identity, direct reading from /data/local/tmp PASS, root-created relative and absolute links DENIED, and app-created private cache scratch PASS (both link targets, both traversals, cleanup). Detached bind and root namespace view were failed or unavailable. This is not a successful production bind result.

HF01 replaces Android grep's unsupported 256 repetition interval with an explicit bound and ASCII validation, preserves protocol 1, adds bounded stage-specific diagnostics for detached bind failures, and acknowledges the private cache alternative in the assessor. Old evidence remains readable.

ROOT02 tests an existing persistent app-owned **files** directory, not cache, via a new idle-by-default standalone SMAPI probe. It does not change any other mod, save, Android package, SELinux labels, permissions outside the scratch fixture, SMAPI launch flags, or mounts. No permanent data store is installed.

## Evidence phases

1. Actual SMAPI process exclusively creates a token-specific directory directly inside existing /data/user/USER/com.game.cinderbox/files. It creates a challenge file, its own two symlinks and an empty root staging directory. It reports identity and reads/link identity in that process.
2. Root captures matching package UID process identity, exact installed APK hashes, app-created marker/link ownership and SELinux context. Root never joins the app mount namespace.
3. With all game UID processes stopped, root validates canonical paths, ownership and exact marker/link targets. It creates a new challenge file and two links within only the app-created staging directory and sets their owner/group to the app UID and marker GID (using no-follow chown for symlinks). It observes inherited SELinux labels, never rewrites them. Existing app-owned marker/links are left untouched. Root-created links target the app-owned store; no production data is linked.
4. A new game process tests both sets and root-created marker from actual SMAPI; root captures identity and metadata again. The assessor requires matching package fingerprint, both process identities, a different PID/start pair, stable matching app/root ownership and labels, enforcing SELinux and positive managed reads and link identities.
5. Once game is stopped, root removes only the exact known file/link names and empty fixture directories. Unexpected state or partial staging is refused; inspect only that token path before attempting any recovery. No recursive deletion. A failure still carries diagnostic evidence; never weaken SELinux to obtain a pass.

The positive classification is restricted to these disposable fixtures and exact device/app identity. It does not admit persistent deployment, root mounts, or SMAPI Mods redirection (ROOT03).

## Termux operation (owner device, Android user 0)

Download the exact-source **cb-root02-qualification-kit** from Actions. `gh run download RUN_ID -R Mikeyphw/Cinderbox-Companion -n cb-root02-qualification-kit -D "$KIT"` extracts it automatically. For an already downloaded artifact, verify its outer SHA-256 against GitHub artifact metadata before extracting to a fresh directory using `python -m zipfile -e "$ZIP" "$KIT"`. Verify inner checksums before any root operation.

Use the same KIT, TOKEN and Android user throughout. Close Cinderbox and Companion, uninstall/disable the old Root01 probe, then:

```sh
KIT=/sdcard/Download/CB-ROOT02-Test
MODS=/sdcard/StardewValley/desktop/Mods
MOD=$MODS/CinderboxPrivateProbe
(cd "$KIT" && sha256sum -c SHA256SUMS) &&
test -d "$MODS" && test ! -e "$MOD" && test ! -e "$MODS/.CinderboxPrivateProbe" &&
python -m zipfile -e "$KIT/CinderboxPrivateProbe-1.0.0.zip" "$MODS" &&
TOKEN=$(python -c 'import secrets; print(secrets.token_hex(16))') &&
printf '%s\n' "$TOKEN" > "$KIT/token.txt" &&
python -c 'import pathlib,json,sys; pathlib.Path(sys.argv[1]).write_text(json.dumps({"Token":sys.argv[2],"Phase":"create"}))' "$MOD/config.json" "$TOKEN"
```

Launch Cinderbox with SMAPI; reach title screen; keep it alive.

```sh
TOKEN=$(cat "$KIT/token.txt")
LOG=/sdcard/StardewValley/desktop/ErrorLogs/SMAPI-latest.txt
grep -F 'CB_ROOT02_REPORT ' "$LOG" | grep -F "$TOKEN" > "$KIT/create.log" &&
test -s "$KIT/create.log" &&
su -c "/system/bin/sh '$KIT/cb_root02_device.sh' capture-create '$TOKEN' 0" > "$KIT/create.tsv" &&
cat "$KIT/create.log" "$KIT/create.tsv"
```

Check MEASURED and CAPTURED before continuing. Completely close Cinderbox (force stop via Android app info if necessary; root stage refuses if any same-UID process remains). Do not force-stop while the game is saving. Then:

```sh
su -c "/system/bin/sh '$KIT/cb_root02_device.sh' stage '$TOKEN' 0" > "$KIT/stage.tsv" &&
cat "$KIT/stage.tsv" &&
grep -q STAGED "$KIT/stage.tsv" &&
python -c 'import pathlib,json,sys; pathlib.Path(sys.argv[1]).write_text(json.dumps({"Token":sys.argv[2],"Phase":"verify"}))' "$MOD/config.json" "$TOKEN"
```

Launch again with SMAPI, wait for title screen and keep the game alive.

```sh
grep -F 'CB_ROOT02_REPORT ' "$LOG" | grep -F "$TOKEN" | grep -F '"phase":"verify"' > "$KIT/verify.log" &&
test -s "$KIT/verify.log" &&
su -c "/system/bin/sh '$KIT/cb_root02_device.sh' capture-verify '$TOKEN' 0" > "$KIT/verify.tsv" &&
cat "$KIT/verify.log" "$KIT/verify.tsv"
```

Close Cinderbox again after capture, then:

```sh
su -c "/system/bin/sh '$KIT/cb_root02_device.sh' cleanup '$TOKEN' 0" > "$KIT/cleanup.tsv" &&
python -c 'import pathlib,json,sys; pathlib.Path(sys.argv[1]).write_text(json.dumps({"Token":"","Phase":""}))' "$MOD/config.json"
python "$KIT/cb_root02_assess.py" --create "$KIT/create.tsv" --stage "$KIT/stage.tsv" --verify "$KIT/verify.tsv" --cleanup "$KIT/cleanup.tsv" --create-log "$KIT/create.log" --verify-log "$KIT/verify.log" > "$KIT/assessment.json"
cat "$KIT/assessment.json"
python -m zipfile -c /sdcard/Download/CB-ROOT02-Results.zip "$KIT/create.tsv" "$KIT/stage.tsv" "$KIT/verify.tsv" "$KIT/cleanup.tsv" "$KIT/create.log" "$KIT/verify.log" "$KIT/assessment.json"
```

Send the ZIP. Uninstall the temporary probe afterwards. If any phase fails, keep the preceding evidence and failed phase output; do not reuse the token, force permissions, run cleanup blindly, or change SELinux state. An interrupted creation/stage can leave only the token-specific scratch fixture; a later manually reviewed cleanup of the known entries may be necessary. The kit does not delete unexpected contents.

## Interpret

- PRIVATE_ROOT_MANAGED_SYMLINKS_PROVEN: restart, app-created and root-created links and exact challenge reads, stable matching owners and SELinux labels, and cleanup proven. Investigate SMAPI Mods redirection separately.
- PRIVATE_APP_SYMLINKS_PROVEN_ROOT_NOT_QUALIFIED: persistent app-owned native links are viable, but root-created links/labels/ownership or policy failed. Consider an app-context provisioning bridge rather than global policy changes.
- PRIVATE_APP_SYMLINKS_NOT_PROVEN: the persistent candidate did not pass.
- INCONCLUSIVE: missing phase/failed cleanup/identity/metadata or malformed report. Inspect the evidence rather than declaring success.

The assessor trusts operator-collected diagnostics; it is not a hardware attestation. Hosted tests qualify synthetic fixtures and offline evidence only.
