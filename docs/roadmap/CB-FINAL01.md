# CB-FINAL01 — Flat chrome, storage diagnosis and real log viewing

User-directed replacement of the prior bordered visual treatment. Keep all current
workspace and parent route IDs, safety reviews, transactional mutations, release
policy and authentication requirements. This first lane does not claim visual
sign-off, a completed global five-destination navigation rewrite or real command
delivery.

## Implemented

- Icon-only workspace tabs and global actions, with accessible descriptions and
  the existing test tags and selected semantics.
- Remove decorative surface, secondary-button and filter-chip borders across the
  touched screens; use filled fields for main library, discovery and saves.
- Classify SAF by exact provider/document ID, recognize the Cinderbox Saves tree,
  avoid automatically replacing the active installation with unrelated/staging
  trees, and distinguish empty readable listings from failed Shizuku/SAF queries.
- Keep the active game when the storage-permission prompt is dismissed; allow
  failed local inventory scans to retry on re-entry and show a file-access CTA.
- Add a separate read-only Console destination: explicitly select a SMAPI log,
  watch its bounded latest complete lines while the screen is started, filter
  and search, pause/resume and follow the latest entry. Retain the previous
  snapshot if an open fails. No online upload or execution.
- JVM tests for SAF classification and log decoding.

## Qualification required

Native Android build and existing safety tests, hosted device navigation smoke,
then a physical Android 16 test with the actual Cinderbox directory. Test empty,
missing, inaccessible and revoked trees, explicit staging, and a live growing log.

## Remaining

- True per-destination storage provider model for Mods/GameFiles, partial
  read-only mod inventory, and explicit recovery policy. Privileged save providers
  are deliberately not extended to arbitrary Mods/GameFiles paths here.
- Replace the existing three workspaces with five primary icon destinations and
  contextual actions; migrate all legacy journeys before removing routes.
- Complete design-system consolidation, remaining legacy controls, and review
  real screenshots. Historic frozen HTML references are not approval of the new UI.
- Discover the actual Cinderbox log path and implement an authenticated,
  session-bound Cinderbox-only command transport using the normal SMAPI game-thread
  queue; neither Android SMAPI runtime nor Android Stardew compatibility is in
  scope. Do not claim commands are available until end-to-end device evidence.
