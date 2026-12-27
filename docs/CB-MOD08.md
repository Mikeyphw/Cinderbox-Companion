# CB-MOD08 — Mod health and diagnostics

## Operator workflow

1. Open Advanced mods → Health. The action is available even if installed-mod
   loading failed. A failed archive review also has **Diagnose installed mods**.
2. Scan the actual Mods root used by ModFileManager. Review blockers, warnings,
   and informational findings, or search by path, mod ID, or issue.
3. Copy repair paths and steps for an issue. Back up the affected mods/configs
   and stop the game before manually changing the installation. Rescan after
   making repairs; reopen/refresh the archive's review to get a new preview.
4. Open the SMAPI log tab and select SMAPI-latest.txt or another UTF-8 log
   (maximum 4 MiB). This analyzes timestamped or bracketed error/warning lines,
   counts them and presents the first 500 matching observations with line
   numbers. A reported SMAPI/game version is a hint from the selected session,
   not proof of the current installation. Clear removes in-memory log results.

## Scope and safety

- Recursive read-only scan uses the same root, case-folded identities, path
  rules and hidden/legacy-disabled conventions as mod management. Nested
  organization is allowed; ambiguous manifests, links, case collisions and
  inaccessible paths are reported. No links are traversed. Known transaction
  directories at Mods root are excluded; the health scan cannot trigger
  journal recovery, migrate legacy names, change files, or authorize installs.
- Valid manifests elsewhere remain visible if an entry is unsafe or invalid;
  incomplete inventory is shown explicitly. Empty categories are informational
  rather than falsely reported as broken mods. Asset subfolders within a
  manifest-bearing mod are not counted as missing-manifest mods.
- Duplicate UniqueIDs include disabled copies and their paths. Enabled mods are
  checked for required and optional dependency/provider presence, disabled or
  ambiguous providers, minimum versions and minimum SMAPI API version. Missing
  required dependencies in an incomplete scan are marked uncertain. Version
  comparison uses existing conservative local rules; unknown versions do not
  imply compatibility.
- Scan limits: 48 levels, 250,000 directory entries, 10,000 mods, 256 KiB per
  manifest, 32 MiB total parsed manifest bytes, 2,000 primary findings and
  64 related paths per finding; limits are surfaced. SMAPI API findings are
  separately bounded. No log file retention, token access, network, uploads
  or guessed paths from log content. Imported log text stays in memory and
  can contain personal details; review before sharing.
- Repair guidance and copy actions are deliberately non-mutating. Do not
  automatically delete duplicates, empty folders, or rewrite manifests. Existing
  install, replacement, rollback, and profile safety gates stay authoritative.
  Archive manifest validity is checked before the installed inventory; inventory
  failure points users to Mod health. The diagnostic report is not an approval
  key and cannot make an invalid archive/install eligible.

## Qualification

- JVM: mixed nested healthy/broken inventory, duplicates (including hidden
  folders), dependency/version diagnostics, case/path/symlink refusal, bounded
  manifest reads, unchanged filesystem, valid log formats and size/count limits.
- Android: actual parser and strict preview refusal alongside diagnostic success;
  invalid review action routes to health while discard/install safeguards remain.
- Physical Android 16: inspect a copy of a real Mods tree with known duplicate IDs
  and malformed manifests; check paths against a file manager, import an actual
  SMAPI log, confirm copies/configs remain untouched and rescan after manual
  repair. Verify an ordinary new archive can then be reviewed without weakening
  archive/destination checks. Physical results are not inferred from source CI.
