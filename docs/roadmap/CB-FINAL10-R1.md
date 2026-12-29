# CB-FINAL10-R1 — inline installed mod information and loader-independent states

Small corrective overlay before FINAL11; cumulative on unpushed FINAL09/FINAL10.

## UX
- Main My Mods and secondary advanced local inventory share a flat, borderless expandable row, keyed by folder and normalized UniqueID; only one row opens at a time.
- Tap name/summary or chevron to disclose inline description, compatibility findings, declared non-loader requirements, update cache/freshness, configuration and exact folder. Technical metadata has a second compact disclosure.
- Icon-only actions have Material3 long-press tooltips and accessible descriptions. Nexus opens the existing native listing; available update links are validated. The inline update check checks enabled mods (existing library workflow); an explicit Advanced mod actions entry retains the single-mod update checker and separate deep route.
- Selection mode retains selection behavior. Duplicate copies can be inspected inline by folder without permitting ambiguous profile or destructive actions. Switch still uses the reviewed membership request. Backup/remove open a provider-bound exact-folder and version review, must confirm the game is stopped, and use existing snapshot / removal transactions. Expansion starts no filesystem or network operation.

## Dependency policy
- Ignore all MinimumApiVersion declarations, and explicit SMAPI / Pathoschild.SMAPI dependencies or content-pack provider references case-insensitively, for local compatibility, health, dependency search and planning, loadout closure, exact update review and remote requirement assessment.
- Preserve raw manifest fields/fingerprints and actual log/loader version evidence; loader/runtime and Android qualification are not asserted by a successful mod audit.
- All actual mod dependencies, including lookalike IDs, remain enforced. Optional/required semantics and transaction safety unchanged.

## Validation
- 1,134 host source/automation tests run; 1,129 passed, 5 skipped. Updated old source gates to validate shared row wiring and new loader exclusion contract.
- Added JVM regressions across compatibility, health, remote requirements, dependency planner, loadout, update verification; added Compose device cases for expansion, read-only duplicates and long-press tooltip.
- Gradle wrapper requires unavailable download (network unreachable); no Kotlin build, instrumentation, screenshot or physical-device qualification in this environment.
- No push. FINAL11 remains next.
