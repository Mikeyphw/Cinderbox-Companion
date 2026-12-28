# CB-WORK06 — Native Steam & Saves workspace expansion

Built on WORK05. The Steam & Saves workplace has five functional destinations:
- Saves: local-only metadata observation, search, explicit scan, local viewer,
  per-save backup entry and navigation to reviewed cloud operations. Legacy
  bundle import and export workflows remain intentionally reachable rather than
  introducing a new save-write implementation.
- Cloud: explicit listing, local/cloud/both filters, sync history and reviewed
  individual push/pull entry points. Catalog listing does not download every
  SaveGameInfo; individual save review reads only the selected cloud metadata.
  Unavailable inventory is not a successful empty result. Stale results are
  cancelled and session identity is checked before publishing cloud observations.
- Backups: native index of both local and backup-only farms, per-save snapshots,
  explicit backup creation and reviewed restoration. Existing pre-restore backup,
  write verification and compensating rollback are retained; the game must be
  acknowledged closed and an observed running game blocks native writes.
  Missing local destinations are not restored automatically.
- Game files: existing read-only installation/SMAPI and protected setup actions,
  native refresh controls and reduced redundant shell.
- Account: local connection state, remembered account indication, explicit Steam
  login and confirmed disconnect/forget, without displaying credentials.

Cold automatic session recovery is activated by Cloud or Account, not by
opening local Saves, Backups or Game files. Existing manually initiated login,
game entitlement and reviewed sync service boundaries remain unchanged.

Source tests cover route isolation, scoped observations, account confidentiality
and reviewed backup guards. Isolated Android backup-index fixture is included;
hosted Android compilation, runtime and physical device qualification are
separate. No live Steam account or saves were accessed during implementation.

Next: CB-WORK07 — cross-workspace operation center and workflow integration.
