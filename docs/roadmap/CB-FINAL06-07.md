# CB-FINAL06 + CB-FINAL07 — Combined provider-backed profiles, backups and GameFiles access

Predecessor: merged FINAL05, master 9af3d2eb7e407e772522c1d63e7accec0626b6d1.
No changes to Android Stardew, Android SMAPI or the Cinderbox runtime.

## FINAL06
- Profile creation uses fresh provider inventory. Review and apply bind provider, root
  key, inventory metadata, exact moved-folder hashes and undo receipt. A separate
  private folder journal and retained inverse prevent organization/profile undo
  receipts overwriting one another. Older metadata-only undo receipts cannot
  authorize a new physical undo. Existing legacy recovery remains supported.
- Direct, authorized Root and Shizuku use the same transaction machinery.
  Snapshot creation and restore review exact identity, version, provider and bytes.
  Exact restore replaces the config with the retained configuration, unlike normal
  archive updates. Retain the current mod before replacement. Duplicate IDs,
  destination collisions, changed bytes and unrelated targets refuse.
- Profile config backups read bounded exact root config.json through the selected
  provider. Restore stages only the selected mod (not the whole library), retains
  the current config and complete mod, then performs one exact archive replacement.
  This is deliberately not an in-place privileged file overwrite.
- Existing legacy and workspace screens share reviewed paths; stopped-game
  acknowledgment, stale-review rejection and explicit recovery from Backups.
  Privileged worker independently checks game processes and pins the provider.
  Abandoned pre-journal staging remains a manual inspection boundary.
- Shizuku UserService version 6 carries the new exact-restore, snapshot-export and
  config-read operations via the existing bounded descriptor transport.
- Config capture is per-file consistent, not an atomic multi-mod snapshot. A legacy
  retained snapshot without a stored checksum gets a fresh exact review. An
  interrupted profile switch rolls back mod bytes; a previous metadata-only undo
  label may no longer be available.

## FINAL07
- GameFiles access display and an explicitly initiated direct read/write probe are
  accessible from both the Game tab and advanced game setup. All Files access has
  an actionable shortcut; exact destination folder grants and retries remain
  separate from mod/save grants. Probe only a verified target or its verified
  immediate parent; never blindly create GameFiles or test an arbitrary ancestor.
- A successful read or temporary write test is diagnostic, not approval to install
  or change an existing game. Steam admission, integrity checks, verified rollback
  and ownership remain unchanged. Root/Shizuku/SAF GameFiles **writes** are not
  implemented by this overlay; direct access is still required for game deployment
  and protected game recovery. No arbitrary privileged game filesystem endpoint.

## Qualification
- Host source tests and CI policy tests run locally; new native exact-restore,
  stale-source/destination refusal and snapshot-export tests added.
- Android compilation, native unit tests, Root app_process / Shizuku Binder
  transport, process death, real storage access and device testing require hosted
  CI and physical Android 16 qualification. Not a release or device acceptance.
