# CB-FINAL10 — Game, Saves and Settings UX

Cumulative local WIP, not pushed. Includes FINAL09 and all previous changes. FINAL11 has not started.

## Game
- Flat pinned title with refresh/operations icons; compact neutral game icon instead of the fabricated landscape; one explicit Steam/download action. Installation candidate and integrity/entitlement limitations remain clear.
- Real GameFiles destination status, compact provider read observation with expandable diagnostics, explicit retry, folder grant, direct write test and provider settings. Direct read failure is distinguished from privileged read access and neither authorizes deployment.
- Flat setup, installation health, loader/recovery review; standard progress and input controls instead of pixel chrome. Existing protected update, rollback, recovery, branch selection, Steam entitlement and alternative-path gates are preserved. No game/loader runtime code changed.

## Saves
- Compact keyed rows, icon search/refresh/cloud/backup/sync actions, exact folder navigation, filter-specific empty states and actionable failure messages. Local-first behavior preserved.
- Selected save review initially reads local metadata; "Check Steam Cloud" explicitly obtains the selected cloud listing. Sync review is still gated by known local/cloud inventories. Cloud observations reset on resume; outstanding reads cancel on pause. 
- Backup index/detail and farm viewer flattened, viewer tabs icon-only; retained snapshot creation/restore still require local presence and the closed-game acknowledgement. Confirmation is bound to the displayed save and exact retained snapshot; legacy restore requires explicit closed-game acknowledgement as well.
- Lowering backup retention now requires confirmation because older snapshots may be pruned.

## Settings
- Flat categorized hub with direct Nexus access, Steam account, storage provider, save preferences, mod downloads and app preferences routes. All settings and pre-login settings remain accessible; no new primary navigation destinations.
- Status-only screens refresh locally rather than querying GitHub release metadata. Actual access observations, Root opt-in, Shizuku controls, SAF/All Files handling and exact-destination restrictions preserved. Credentials masked, destructive key removal and Steam logout confirmed.
- Standard flat fields, section layout, controls and progress styles across touched screens. Existing advanced guides and safety warnings retained, historical import/sync workflows and legacy styling outside this scope remain for FINAL13.

## Validation
- Host devtool suite: 1,131 tests collected, 1,126 passed, 5 skipped.
- CI policy suite: 25 passed.
- 12 selected Game/Saves/Settings/Downloads and deployment safety source gates passed.
- Six additional FINAL10 source regressions, and updated synthetic/native fixtures.
- Android SDK/Kotlin compiler and physical Android 16 hardware unavailable here. Native compile, instrumentation, pixel inspection, Steam authentication and provider/device actions are not qualified. Some older visual captures still reflect the historical navigation and will need FINAL13 modernization. No publication or release switches changed.

Next: FINAL11 — complete live SMAPI console, automatic log discovery and session history. No push until authorized.
