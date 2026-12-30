# CB-UX01 — Direct action policy

Base: upstream master at 98f1b871342150e77375219fa802e70702ff910b (PR #124).
This is a new unpushed WIP, not a replay of the old FINAL11 cumulative archive.

## Changes
- Local and legacy profile selection is a command: the view model prepares the loadout internally, retains the profile intent journal, validates the exact inventory and folder witness, then deploys. Existing cached membership changes from PR #124 remain intact. Organize enable/disable now uses the same membership command, rather than separately mutating folders.
- The local and installed-detail backup buttons execute the snapshot transaction immediately. Mod removal presents one item-specific confirmation, then checks the version, provider, exact bytes and snapshot before removing. Empty-category removal and profile/backup deletion retain confirmation.
- Move/create/rename/undo folder commands prepare and commit in the background; recover and restore commands use their existing recovery/rollback engine without a review dialog.
- ZIP import binds the receipt created by enqueue to the install attempt. The Downloads Install button binds the displayed queue head. A ready unambiguous archive commits after validation; real replacement decisions or blocked archives expose a separate Resolve archive issue action. Queue head, archive checksum, provider, exact update metadata, batch policy, storage witness and rollback are still enforced. A changed queue head is not substituted.
- Direct download staging also refuses automatic installation when the game is observed running, retaining the archive. The existing download-only preference remains, as do explicit browser and exact update admission policies.
- Normal portable profile import is direct; duplicate/protected names require a different name. Legacy save backup, save restore, save bundle import, sync direction, protected game update/rollback/recovery and account disconnect use their existing command handlers directly. Sync still generates and rechecks an exact preview internally; real sync conflicts remain choices.
- Existing explicit permission grants, destructive retention changes, irreversible SMAPI replacement warning, and discard/cancel-partial-data controls remain. No feature or release safety flag is changed.

## Safety and limitations
The existing PR #124 contract treats a labelled direct command as user authorization;
it does not treat it as proof of a stopped game. Positive running-game observations
block the affected mutation; UNKNOWN is not a verified idle state and retains the prior
provider semantics. A process observation is not an exclusive game-launch lock.
No permissions are silently granted. This overlay does not implement durable deferred
automatic application on game exit. Running-game retries are explicit for now.

The later CB-UX02–04 graph, fast command/index, pending-state and profile work is still
required. Some profile/organization/import preflight work remains heavyweight, performed
off the UI thread; no latency claims are made. CB-UX07 is still needed for automatic
privileged/exact-file/batch installs, updates and dependency resolution. The real-conflict
archive options panel remains as an escape hatch, not a routine approval page. Broader
save/game recovery architecture and physical qualification belong to later overlays.
Existing safety checks and exact witness requirements remain intentionally conservative.

## Validation
- Full lightweight Python source-contract suite, including new CB-UX01 checks.
- Added Kotlin unit regression for the exact receipt returned by a queue enqueue,
  including a different head and a refused stale receipt. Kotlin/Android execution
  is not qualified locally (Gradle distribution/Android SDK unavailable).
- Source gates that required a UI confirmation were updated to require direct
  command routing while retaining the backend witness, permission, recovery and
  release constraints. No CI workflow was modified; run the new source gate
  explicitly or as part of full source discovery.
