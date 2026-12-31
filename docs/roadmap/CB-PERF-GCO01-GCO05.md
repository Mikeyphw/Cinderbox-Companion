# Cinderbox Performance 0.13.0-alpha.16 — GCO01–GCO05 experimental adapter

Base: alpha.14 / d38a013daf7c5d295ec22384761dfab05e5ecad0. Upstream source reference:
Karthus3560/stardew-g-core at cf5b521a0026070bab162e24cc41798dd7979c05
(1.14.0 C# manifest; 1.13.0 was released without a separate source commit).
No G-Core, game or MonoGame assembly is distributed or linked by this adapter.
The installed G-Core DLL, including any SMAPI rewriting, remains authoritative.

## Admission and safety
- Optional exact SMAPI ID K4rthus.StardewGCore, entry DLL StardewGCore.dll and unique loaded assembly.
- `cb_gco_status` emits a bounded JSON status record with loaded version, MVID,
  runtime fingerprint, per-site IL hashes, patch ownership, timing/allocation counters and independent hook outcomes.
- `GCoreProfiling` is off by default; when enabled the observational prefixes/finalizers
  measure real calls, allocations and exceptions without substituting native results.
- Every mutating option is false by default. A separate reviewed
  `GCoreApprovedFingerprint` configuration value must match the loaded runtime
  identity exactly. A reported hash alone is NOT evidence of reviewed compatibility.
  Do not copy a hash into the field before review of actual IL and device qualification.
- Source-shaped transpilers refuse ambiguous call patterns. No version string alone
  authorizes a hook, no user settings altered, no dependency-wide unpatch.
- Ownership is checked when installing and binding plans, again at one-second
  boundaries and before roof generation. Late incompatible changes cause native
  fallback; this is not an atomic cross-mod Harmony registry lock.
- GCO01 profile/identity status is independent of CP/SCO/SVO admission. Incompatible
  experimental run settings are marked custom in qualification reports.

## Implemented candidate paths
| Overlay | Switch | Candidate |
| --- | --- | --- |
| GCO01 | GCoreProfiling | Inventory and native per-method timings, allocation totals, maximum and exception counts. |
| GCO02 | GCoreDispatchFilter | Scoped array filtering in central update, world, sorted and HUD event bodies; skip only an unpatched empty base method with constant name and original Guard. |
| GCO03 | GCoreDispatchDelegates | Cached original Guard, constant labels and typed argument delegates; reuse callback per module and preserve original order and native error isolation. Noneligible sites use original loop or filter only. |
| GCO04a | GCoreLitterCap | Stop initial map scatter at existing 5000 limit (first 5000 native entries preserved); optimize the under-tree site only outside protected exception regions, otherwise retain native trim. Native roof loop remains unchanged. |
| GCO04b | GCoreLitterSpatial | Ordered grid candidate selection for the native update and draw loops; native viewport predicate remains authoritative; reindex changed candidates; reset on warp/day/title/content invalidation. |
| GCO05 | GCoreRoofCache | Replace native retained RGBA arrays with weak-keyed bit masks only when the exact Solid opacity consumer and dictionary producer are both recognized. 2 MiB pixel mask payload and 128 entries, FIFO eviction; initial GPU readback remains native. Invalidation returns cache to empty. |

The spatial index assumes the reviewed source's append-only per-location leaf lists,
native position mutations during the guarded update, and synchronous game thread.
The roof token representation must not escape into another pixel consumer; this
is why the reviewed identity and paired producer/consumer admission are required.
A different compiler's IL or a foreign owner can refuse individual candidates.
No cross-mod effect ownership is changed. GCO03 does not optimize separately
registered anonymous feature event loops yet; GCO06+ remain separate work.

## Testing and device qualification
1. Run existing managed qualification workflow; the synthetic kernel tests cover
   fingerprint mismatch, no-op/base conflict, dispatch order and Guard isolation,
   dynamic module array replacement, viewport candidate parity and movement,
   cap-overflow fallback, opacity threshold, native-array fallback and cache eviction.
   These tests do not execute the actual G-Core assembly.
2. Install only the new Performance ZIP, leaving G-Core unmodified. With every
   mutation and profiling disabled, the launch identity report is exported if
   G-Core is registered, even if its binary is refused.
3. Enable only `GCoreProfiling` (GMCM or config.json), restart, follow a repeatable
   route: first warp to a large farm, repeated warp, autumn leaves, rain,
   tree-heavy areas, menus and day transition. Save or return to title. Send
   `gco-reports/gco-profile.json`, `gco-reports/gco-identity.json`, SMAPI log if
   available and the exact installed G-Core DLL for review. No console needed.
   The optional `cb_gco_status` command remains available.
4. Only after target IL review, set the exact reviewed fingerprint and qualify
   each switch in isolation, then combined. Compare ordered leaf placement on
   fixed save/day, gust interactions, moving leaves, roofs with seasonal skins,
   error isolation, graphics resets/asset invalidation and return to title.
   Inspect admitted sites and counters before claiming any improvement. Compare
   P50/P95/P99 frame times, 1% lows, GC and readbacks against the same baseline.
5. If any hook is refused, leave it native. For rollback set the relevant switch
   false (or remove reviewed fingerprint), then restart. Do not deploy a modified
   G-Core DLL or change G-Core visual feature settings to obtain a benchmark.

## Android automatic reporting (alpha.16)

Reports are stored in the installed Cinderbox Performance mod directory:

- `gco-reports/gco-identity.json`: one identity snapshot per launch if G-Core
  is registered or GCO capture was requested, including refusal reason.
- `gco-reports/gco-profile.json`: latest cumulative session snapshot after
  loading a save, every 60 elapsed seconds during world-ready play, after
  saving and on return to title, only when profiling or a GCO candidate was
  requested at launch. The previous gameplay report survives a launch without
  gameplay capture. Multiple saves/worlds in one process share cumulative counters.
- Both include a session UUID, UTC capture timestamp, elapsed session time,
  requested launch switches, Performance version, G-Core runtime identity,
  per-method counters and hook admission/refusal. They do not include save
  names, player names, filesystem paths or save contents.
- Each report is bounded to 256 KiB, with two fixed destinations and one
  transient same-directory file per write. Serialization/non-destructive
  replacement is synchronous on the game thread only at checkpoints (never on
  every frame); errors retain the last successful file and are logged once
  until recovery. Periodic failures retry no faster than once a minute.
  A forced process kill may lose the last interval; save/title checkpoints
  provide the most recent snapshot. No files are uploaded automatically.
- Profiling defaults remain off. Exporting inventory does not approve a runtime
  fingerprint or enable mutation. The private-game-reference and real-device
  qualification gates remain unchanged.
