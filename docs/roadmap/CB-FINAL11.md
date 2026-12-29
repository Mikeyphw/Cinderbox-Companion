# CB-FINAL11 — Shared live SMAPI console

Scope: a read-only, app-scoped live log engine and session history, before interactive
command delivery and additional console surfaces. Cumulative on FINAL09/10/R1 and
PR #117 CI corrective commit. No push.

## Architecture
- Koin application singleton with one reference-counted, lifecycle-bounded reader.
  Screen navigation does not create a second poller. Pausing stops reads; no polling
  without a visible surface lease. Future overlay or tile activity can acquire the same engine.
- Automatic discovery of the exact SMAPI-latest.txt filename in fixed Cinderbox
  desktop, StardewValley, loader, GameFiles, config and Cinderbox package-specific
  external/private ErrorLogs candidates. These are candidate locations, not claims of
  verified on-device layout. No recursive scan or user-controlled privileged path.
- Direct first/explicit provider preference for ties; already authorized Shizuku,
  explicitly enabled Root, and valid persisted SAF ErrorLogs grants are alternate
  providers. Periodic discovery selects the freshest readable candidate; only the
  chosen provider is polled between discovery passes. Explicit document and exact
  external-storage ErrorLogs tree selection remain available. A tree re-resolves the
  latest child every read; manually selected nonseekable virtual documents are refused.
- Narrow no-argument, capped read-only Shizuku endpoint (ABI version 10), and fixed
  root app_process worker; no permission request, command submission, arbitrary file
  access, or real game data mutation. Isolated lab never uses production paths or
  privileged providers.
- Descriptor window: 128 KiB tail, 512-byte prefix, size, inode/device evidence.
  Read only complete lines; retain partial boundary until newline. Identity change,
  shrink, prefix changes and overlapping-byte changes split and archive a session.
  Excess growth is reported as an observation gap; identical rewrites with no
  observable difference cannot be detected. No claims that a game is running or that
  the entire original log has been captured.
- Private atomic snapshots: up to 12 sessions (including the current one), up to
  2,000 lines and 256 KiB UTF-8 text per session. Oversized line clipped to 4,096 chars;
  old output trimmed with indication. History is local and not uploaded; explicit
  clearing deletes archived snapshots only, not game logs or the current session.
  A process restart retains the previous snapshot as an ended observation, not an
  inferred game process boundary. Storage errors remain visible.
- Flat Console screen retains search/severity filtering, follow, pause/resume, adds
  source options and history with accessible long-press icon actions. Old standalone
  document tail removed. No game overlay, Quick Settings TileService, LSPosed module,
  or interactive SMAPI bridge in this overlay; they can use the shared engine next.

## Validation
- Host suite: 1,138 tests, 1,133 passed, 5 skipped; new console source contracts
  and versioned Shizuku gate included.
- Added JVM cases for complete-line append/no duplicates, rotation on replacement
  and shrink, same-size rewrite and copy-truncate/regrowth, read gaps, partial
  boundary, retention and source transitions. Added private Android fixtures for
  descriptor/wire round-trip and restart/clear history.
- Gradle wrapper download is blocked (network unreachable); no native build,
  instrumentation, device log-path verification, root/Shizuku performance or visual
  qualification claimed. Direct/Root/Shizuku candidate layout must be qualified on
  the actual Cinderbox build. Android CI will compile JVM and instrumentation tests
  on the next authorized push; the new synthetic history instrumented class should
  be run separately on a private emulator.
