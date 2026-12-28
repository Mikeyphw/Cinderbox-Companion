# CB-FINAL07/08 cumulative WIP — Discover regression and privileged new GameFiles deployment

Base: merged FINAL06/07 master a04b03b6859fe5d360a305d5c6da37882701c30a,
PR #116 head 6985d0beaff296b232b801a4746a6744ec3e697c.
No remote push, deployment, game runtime edits, signing or release.

## FINAL08 navigation regression

The exact hosted R48 job failed at independent_discover. FINAL08 placed the
local-to-Discover shortcut inside Actions and gated that menu on editable
inventory. Restore a single reachable shortcut in the My Mods heading alongside
the existing five primary destinations; it remains available during loading,
empty, and storage-error states. Keep its original semantic tags, independent
Discover route and profile controls. Real-activity test scrolls to the actual
shortcut and records separate shortcut/destination checkpoints. Hosted R48
rerun is required: diagnosis is based on the source and sanitized checkpoint,
not a complete on-emulator reproduction.

## FINAL07 new-install deployment lane

- Only an absent fixed Cinderbox desktop/GameFiles is eligible. No arbitrary
  destination or app-private path crosses the privileged worker boundary.
  Direct access retains the original gates. A configured Root or already
  authorized Shizuku may be selected before journal creation; a positive
  occupied-target observation refuses rather than trying another provider.
- Steam/PICS build identity, depot manifest IDs, existing manifest cross-check
  and local verification remain mandatory. Download into the existing M24
  journal-owned stage inside app-private files for privileged deployment.
- Bind provider, desktop parent identity, token and full SHA-256 tree digest
  in the existing private download checkpoint before any live storage write.
  The app controls the verified source; the worker receives a bounded relative
  tree frame through app-opened descriptors. Root uses a fixed installed-APK
  app_process entrypoint and Shizuku UserService v9 uses a separate AIDL method.
  Lab access is denied at the worker and candidate selection.
- Worker stages in an exclusive token-named sibling, creates an exclusive
  owner stamp, checks path shape/links/case collisions, syncs each staged file,
  hashes all transferred bytes, checks destination absence and stopped-game
  status, then uses same-parent move without replacement. The shared privileged
  mutation lock serializes execution/recovery. A completed staging tree can be
  promoted after interruption; an owned incomplete tree can be quarantined
  once for retry without deleting its bytes. A foreign stage, second failed
  transfer, changed parent, modified live target, or conflict refuses.
- A lost publication response is reconciled using the same pinned provider and
  exact live bytes. The final ledger is recorded against the fixed destination
  from the byte-identical private stage; reverify live bytes read-only before
  clearing the journal. Retain the installed session marker as recovery evidence;
  it is not authority without the private checkpoint. The verified local stage
  is removed only after checkpoint completion. No automatic provider switch
  after approval; no discard after digest binding.

## Scope and qualification boundary

This implements privileged **new installation** and interrupted initial deployment
reconciliation, not occupied-target replacement, in-place game repair, or the R43
existing-game update/rollback lane. R43 live-update and device acceptance gates
remain disabled. No automatic deletion of privileged game bytes. Quarantined
partial transfers and abandoned private stages may need explicit inspection;
there is no cleanup UI yet. SAF remains read-only.

The descriptor implementation is disk-spooled: plan for private download plus
a second temporary request copy (up to an 8 GiB content budget with 250,000
entries) and shared-storage staging. No unlimited transfer or unqualified
device power-loss guarantee. File syncing and same-volume move are implemented;
Android/FUSE rename semantics, potential game-launch/external filesystem race,
root app_process SELinux, Shizuku service rebind, file ownership/access by
Cinderbox, and real game version/ledger behavior require physical qualification.
Do not enable existing-game updates based on this WIP.

Host source, negative-contract and CI policy tests are available; native JVM,
lint, build and emulator instrumentation cannot be run locally in the scratch
environment (no Android SDK/Kotlin compiler). No device or release claims.
