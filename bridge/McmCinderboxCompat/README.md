# MCM-CB 1.2.0 candidate — cumulative binary compatibility
Target Modern Config Menu 2.5.2, exact user-supplied SHA-256 `1d8ade222590fb4a643d243530742e01962e00d210435ea2a7fcf30e3430caf5`, MVID `6e336f71-0873-4ac2-bc50-f514b8629bda`. No original mod or assets are distributed. The Python bootstrap transform preserves all existing metadata row IDs, assembly identity, original method bodies except the seven-byte Entry prefix (exception-region offsets relocated), manifest, public API, translations and config. The helper is loaded from the same mod directory. Desktop or unsupported runtime returns without installing Harmony patches. Installer is Termux Python stdlib only, version-locked, with private backup and rollback. No automatic dependency installation.

## Qualification matrix
| Overlay | Candidate implementation | Remaining work |
|---|---|---|
| CB01 | Cinderbox direct events, single owner, original pointer fallback | Real device |
| CB02 | asynchronous native KeyboardInput.Show, lifecycle/cancellation fallback | Real IME behavior |
| CB03 | reversible named zones, guarded pre-input and duplicate press filter | Other input mods |
| CB04 | UI scale and inverse MCM animation transform | UI scales and physical mouse |
| CB05 | existing fullscreen/layout logic, bounded window scale, collapsible sidebar and focused-field IME avoidance | Real-device inset ABI and layout |
| CB06 | native touch feeds existing scroll physics, dropdown swipes | Real touch fling |
| CB07 | native touch for sliders, dropdowns, textboxes; stationary long press for contextual actions and pinned tooltips | Richer color-picker gestures and device validation |
| PERF01 | deferred per-font-system reads/registration, original fallback order | First-use timing |
| PERF02 | filtered sorted row window, overscan, extent-preserving spacers, logical controller navigation | Runtime scroll and interaction qualification |
| PERF03 | coalesce clean repeated layouts in same update | Device measurement |
| PERF04 | unchanged, non-forced layouts coalesce; moving/dirty/forced layouts preserved | Device measurement |
| PERF05 | draw-local sampler reuse, required SpriteBatch clipping unchanged | Device measurement; no batching restructuring |
| PERF06 | bounded text caches and idle over-budget owned font atlas reset/dispose | GPU texture lifecycle on device |
| PERF07 | skip idle stock tick work outside eligible menus | Lifecycle |
| PERF08 | latest-query coalescing; stale completion gated, preserve existing worker | Device and large library |
| PERF09 | phase timings and status command | Device baseline |
| INTEROP01 | exact input identity and optional runtime interface binding | Runtime SMAPI rewrite qualification |
| INTEROP02 | Harmony ownership diagnostics, no removal of other owners | Combined mod test |
| INTEROP03 | status, installer checks, managed fixtures and verification matrix | **Physical qualification pending** |

The term "candidate" is intentional: no physical-device testing yet; no device run or performance gain is claimed. UI layout remains largely MCM's own. Do not use this as a verified production release. Stop the game completely before installing. Run `verify` first; set `--mod-dir` if discovery is ambiguous. `apply --game-closed` and `rollback --game-closed` change only the verified original DLL and our helper.

## 1.2.0 mobile completion
- The exact filtered/sorted list is sliced before row allocation; 8-row overscan on each side, full content extent preserved by inert spacers. Original global mod indices remain the row tags. Controller navigation follows the sorted logical index and realizes only the destination window. Scroll-only rebuilds reuse the published ordered snapshot; repeated fuzzy results and exact matching sort inputs are bounded and memoized.
- Sidebar automatically collapses below 900 logical window units; the Mods toggle is always available. The main panel reclaims the unused area, and the current mod and settings remain intact.
- Long press after 550 ms invokes the original context action or pins a tooltip for two seconds. Movement beyond 12 logical units takes precedence; text, slider and dropdown interactions remain immediate.
- During a native keyboard task, use an available Android activity inset/visible-frame ABI or a resized graphics viewport; translate the focused field above the obstruction and restore the root offset when the keyboard ends. Android view measurements are sampled on Android’s UI thread with the standard MonoGame Activity; measured screen pixels are mapped to the game viewport. If neither measurement is available, the pending native task reserves a conservative top safe area instead of retaining the obstructed layout. It is an estimate, not a claimed measured inset.
- At 90 idle ticks after closing MCM, clear over-budget dedicated FontStashSharp atlases (more than two pages or 16 MiB), with exact font assembly identity, invalidation before reset, and disposal after detachment. Shared/external texture pages are not disposed.
- The installer recognizes the exact 1.0.0 and 1.1.0 helpers and journals and upgrades it in-place; the original binary backup and original patched bootstrap hash remain unchanged.

## 1.2.0 regression policy
- Exact IL shape validation for the filter/sort bypass, with a synthetic executable IL fixture that exercises cache reuse and invalidation.
- Android window insets, viewport resizing and task-based safe-area estimates have distinct diagnostic source labels. Actual measurements depend on Android window access; no guess is labeled as a measurement.
- Controller edge steps and cross-pane focus use existing MCM cursor snap and scroll behavior. A genuine hook incompatibility still retains stock code rather than risking the game.
