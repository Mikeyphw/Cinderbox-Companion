# CB-WORK08 — Workspace hardening and visual qualification

- Font-scale-aware workspace chrome: compact two-row global actions and
  three-plus-two tab layout, five tabs in one row where width permits.
  Existing route IDs, selected semantics, and 48dp minimum touch targets
  remain stable. Global pages respect bottom system insets.
- Queue and Activity reuse adjacent parent routes instead of producing a
  navigation loop. Cold parent tab requests take precedence over startup
  restoration. Retired five-tab shell arguments are removed.
- Native pages use the shared global Queue entry; legacy pages retain their
  existing download-activity component. Opening Downloads does not prepare
  a ZIP; explicit review and refresh retain all receipt-bound safety guards.
- A dependency queue opens without scanning all installed mods. The retained
  exact-file selections remain visible before an explicit scan; browser
  handoff still requires a current complete dependency plan.
- Large-font review dialogs put archive metadata and progress into the single
  scrollable body; Close, Discard and Install adapt without changing guards.
  Operation Center actions adapt similarly.
- R48 source gate now recognizes the actual workspace shell. The existing
  offline 320dp/160% real-MainActivity hosted acceptance lane is path-scoped
  on PRs and checks out the exact head, retaining its four scenarios, five
  screenshots, source/installed-APK verification and no-release constraints.
  Additional assertions cover global shortcuts, visible workspace tab targets
  and a Queue/Activity return without navigation duplication.

Host source checks and JVM fixture definitions are not physical-device or
visual proof. The hosted emulator and independent receipt verifier must
complete successfully before claiming visual qualification. No real Steam
account, Nexus credentials, game data or user device are used by this lane.

Next: CB-WORK09 — final migration and cumulative acceptance/cleanup after
WORK08 hosted results; retain compatibility routes until verified.
