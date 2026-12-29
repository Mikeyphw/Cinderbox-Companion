# CB-FINAL09 — Discover, Nexus and downloads UX

Local cumulative WIP; not pushed. Based on the FINAL08-R1 tree already published to PR #116. FINAL10 has not started.

## Discovery and Nexus access

- Compact, borderless default result rows with real thumbnails or a neutral icon, accessible icon actions, and an adaptive grid alternative; large text and narrow screens remain in list mode.
- Dedicated Explore, Search, Categories, Saved and Collections destinations remain owned by Discover. Refine controls edit a draft until applied; offline saved metadata does not perform provider image requests.
- Discover and remote detail use the same bounded saved-card representation. Nexus access is a dedicated credential screen, no duplicate catalog, no automatic catalog fetch and no saved-instance credential state. Key validation is single-flight.
- Remote detail has pinned back/save/files/download actions, lazy grouped file rows, exact file-ID lookup and explicit unavailable/ambiguous states. Provider descriptions, links and compatibility evidence remain bounded and sanitized.

## Downloads

- Compact journal-backed queue and Updates tabs; search, status filters, focused review, per-job progress and exact-file navigation. Review, pause/resume, cancellation, queue movement, evidence and manual browser recovery use existing authority and state gates.
- Advanced browser/legacy/batch tools are disclosed explicitly; legacy polling only runs while those tools are open. History clearing and all-transfer cancellation require confirmation. Pending archive reviews and uncertain outcomes remain protected.
- Detail observes only durable records for the current source/mod/file. Unknown or duplicate file IDs do not resolve to another archive. A refused admission no longer replaces another transfer's global progress.
- Admission and transfer now use the same existing archive storage provider selection and app-private cache check. Direct access retains an actual writable probe; Root and Shizuku use the fixed-root archive worker's review identity. A configured unavailable privileged provider fails closed. No additional prompts, no live Mods mutation during privileged preflight. Final archive preview/apply retain provider pinning, integrity checks and recovery; privileged installation remains staged for review even with automatic direct installation enabled.

## Qualification

Host source suite: 1,125 executed, 1,120 passed, 5 skipped. CI policy suite: 25 passed. Standalone Discover/Nexus/download/UI/profile source gates passed. New Kotlin unit fixtures and updated native instrumentation fixtures are included, but have not been executed: Android SDK/Kotlin build tools and a physical Android 16 device are unavailable locally. No claim of rendered pixel parity, production credentials, actual Root/Shizuku transfers or physical qualification. Legacy advanced screens remain for FINAL13. Existing local catalog inventory observation remains conservative and may be unavailable with a privileged-only folder.

Next planned overlay: FINAL10 (Game, Saves and Settings UX). Do not push this checkpoint until authorized.
