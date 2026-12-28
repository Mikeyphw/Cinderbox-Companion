# CB-WORK04 — Native Local Mods workspace expansion

Stacked on CB-WORK03. Local Mods has five functional destinations:

- Library: local ZIP staging via SAF, mandatory receipt-bound archive review,
  search/filter/sort/group, reviewed enable/disable and organization selections.
  The list uses the same ViewModel projection as Select visible.
- Profiles: embedded loadout tools, exact-profile selection, metadata import,
  export, copy, comparison, reviewed switch and undo, save link management,
  protected-profile-aware reviewed metadata deletion and notes.
- Updates: cached update status, explicit metadata refresh, ignored versions,
  embedded exact-file planner focused on the selected UniqueID.
- Health: embedded diagnostics, log import, dependencies and conflicts. Opening
  this tab does not automatically run a complete diagnosis.
- Backups: retained mod snapshots with refresh and error states, explicit
  game-closed acknowledgement before restoration, and profile config backups.

Legacy manager and detail routes remain available for compatibility. All file
writes go through existing reviewed transactions; no automatic installation,
profile switch or online lookup on entering Library. The import path bounds
SAF archives to 1 GiB and stages only. Restoring a snapshot invalidates old
archive approval rather than automatically preparing unrelated ZIP previews.
Deleting profile metadata deliberately preserves save-link references so
missing links can be repaired explicitly.

This overlay reuses production transactions rather than introducing a new
installation backend or zero-copy deployment model. Local source contracts
cover the native routes, guards and metadata boundaries; hosted Android
compilation and device regression checks are required separately.

Next: CB-WORK05 — native Discover Mods workspace expansion.
