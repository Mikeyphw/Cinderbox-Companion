# CB-FINAL04 — Privileged journaled folder operations

Follow-up to the read-access milestone and PR 113's hosted failures.

## Fixes
- Escape shell dollar expressions in the Kotlin root reader. The intermediate
  fix passed hosted Android compile/JVM checks.
- Centralize the fixed privileged root through CinderboxPaths after the explicit
  non-lab guard. Lab source classification still rejects any new unclassified
  production literal; add a negative test for the worker's lab deny.
- Make contextual navigation targets scrollable in the compact-font hosted
  test, expose selected semantics, and record bounded per-route checkpoints.

## Transactional writes
- Extend the existing ModBulkTransaction physical review, commit and rollback
  logic with a backend seam. Direct access continues to use the same engine.
- Root and authorized Shizuku can run the same fixed-root Mods organization
  engine, including reviewed enable/disable, relocation, category rename/create,
  empty category removal, undo and interrupted-operation rollback.
- Explicitly selected provider is preferred; direct and already authorized
  alternatives are considered only before review. The provider and root identity
  are recorded with the private journal (schema 3). A different provider cannot
  recover or commit a journal. No fallback after approval.
- All journal bytes and undo receipts remain in app-private storage, while the
  worker validates root, path shape, source hashes, destination absence and
  postimage bytes. No recursive deletion/replacement. A fixed lock serializes
  privileged live operations and stops recovery racing a timed-out worker.
- Root uses a fixed installed APK app_process worker with bounded binary input
  and output; Shizuku service version 4 uses the same protocol via Binder.
  Neither transport accepts arbitrary absolute paths, shell commands, game
  destinations, app-private journals, or save data.
- The existing explicit stopped-game acknowledgement and game observation
  remain required; privileged worker rechecks both game package names.
- A complete privileged manifest inventory is required for organization; a
  partial read preview is never mutation authority.

## Qualification and remaining work
JVM loopback tests exercise the shared engine, provider-pinned recovery after a
transport disappears mid-commit, stale approval, destination collision and undo.
Host source and lab negative checks cover the worker scope and lab deny.
Native CI and real rooted/Shizuku device testing are required before asserting
on-device qualification (including app_process SELinux support and service
upgrade/rebinding). No release or deployment policy is changed.

This is the folder-move transaction lane, not the archive installation/removal,
config restoration, profile switching or GameFiles deployment transaction lane.
Those still require direct access until their snapshot/staging/commit/rollback
operations are moved behind equivalent provider-aware protocols. SAF remains
read-only. No changes to Android SMAPI/Stardew runtime.
