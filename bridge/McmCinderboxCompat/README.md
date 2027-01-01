# MCM-CB 1.0.0 candidate — cumulative binary compatibility
Target Modern Config Menu 2.5.2, exact user-supplied SHA-256 `1d8ade222590fb4a643d243530742e01962e00d210435ea2a7fcf30e3430caf5`, MVID `6e336f71-0873-4ac2-bc50-f514b8629bda`. No original mod or assets are distributed. The Python bootstrap transform preserves all existing metadata row IDs, assembly identity, original method bodies except the seven-byte Entry prefix (exception-region offsets relocated), manifest, public API, translations and config. The helper is loaded from the same mod directory. Desktop or unsupported runtime returns without installing Harmony patches. Installer is Termux Python stdlib only, version-locked, with private backup and rollback. No automatic dependency installation.

## Qualification matrix
| Overlay | Candidate implementation | Remaining work |
|---|---|---|
| CB01 | Cinderbox direct events, single owner, original pointer fallback | Real device |
| CB02 | asynchronous native KeyboardInput.Show, lifecycle/cancellation fallback | Real IME behavior |
| CB03 | reversible named zones, guarded pre-input and duplicate press filter | Other input mods |
| CB04 | UI scale and inverse MCM animation transform | UI scales and physical mouse |
| CB05 | existing fullscreen/layout logic, bounded window scale and larger supported rows | Responsive sidebar collapse and keyboard inset not implemented |
| CB06 | native touch feeds existing scroll physics, dropdown swipes | Real touch fling |
| CB07 | native touch for sliders, dropdowns, textboxes | Dedicated long-press and richer color-picker gestures not implemented |
| PERF01 | deferred per-font-system reads/registration, original fallback order | First-use timing |
| PERF02 | existing row culling preserved, sidebar phase timing | **Full construction virtualization not implemented** |
| PERF03 | coalesce clean repeated layouts in same update | Device measurement |
| PERF04 | unchanged, non-forced layouts coalesce; moving/dirty/forced layouts preserved | Device measurement |
| PERF05 | draw-local sampler reuse, required SpriteBatch clipping unchanged | Device measurement; no batching restructuring |
| PERF06 | bounded parsed text/measurement cache and weak deferred fonts | Actual font atlas eviction not implemented |
| PERF07 | skip idle stock tick work outside eligible menus | Lifecycle |
| PERF08 | latest-query coalescing; stale completion gated, preserve existing worker | Device and large library |
| PERF09 | phase timings and status command | Device baseline |
| INTEROP01 | exact input identity and optional runtime interface binding | Runtime SMAPI rewrite qualification |
| INTEROP02 | Harmony ownership diagnostics, no removal of other owners | Combined mod test |
| INTEROP03 | status, installer checks, managed fixtures and verification matrix | **Physical qualification pending** |

The term "candidate" is intentional: several large architectural optimizations are only partial or not implemented; no device run or performance gain is claimed. UI layout remains largely MCM's own. Do not use this as a verified production release. Stop the game completely before installing. Run `verify` first; set `--mod-dir` if discovery is ambiguous. `apply --game-closed` and `rollback --game-closed` change only the verified original DLL and our helper.
