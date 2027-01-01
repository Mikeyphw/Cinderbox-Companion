# Cinderbox Performance 0.13.0-alpha.17 — GCO01–GCO05 experimental adapter

Base: alpha.14 / d38a013daf7c5d295ec22384761dfab05e5ecad0. Upstream source reference:
Karthus3560/stardew-g-core at cf5b521a0026070bab162e24cc41798dd7979c05
(1.14.0 C# manifest; 1.13.0 was released without a separate source commit).
No G-Core, game or MonoGame assembly is distributed or linked by this adapter.
The installed G-Core DLL, including any SMAPI rewriting, remains authoritative.

## Admission and safety
- Optional exact SMAPI ID K4rthus.StardewGCore, entry DLL StardewGCore.dll and unique loaded assembly.
- `cb_gco_status` emits a bounded JSON status record with loaded version, MVID,
  runtime fingerprint, per-site IL hashes, patch ownership, timing/allocation counters and independent hook outcomes.
- Alpha.17 is the active experimental build: once the installed mod advertises
  1.13.0 or 1.14.0, all six GCO switches (profiling plus five mutation switches)
  are enabled and the one-time migration is persisted in Performance config.
  Later user changes are preserved. Other mod settings are untouched. Without
  detected supported G-Core, raw defaults stay off to preserve CP baselines.
- `GCoreExperimentalAdmission` permits a complete runtime fingerprint with
  an empty approved pin on those two versions, subject to each hook's shape
  and ownership checks. This is explicitly not reviewed or device-qualified.
  A nonempty `GCoreApprovedFingerprint` remains a strict pin: mismatch refuses
  mutation even in experimental mode. Disable experimental admission to require
  review. The report distinguishes identityReviewed and admissionMode.
- Source-shaped transpilers refuse ambiguous call patterns, cap/viewport
  constants and unexpected direct roof-cache field consumers. No version
  string alone authorizes a hook; no dependency-wide unpatch.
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
is why the paired producer/consumer and direct field-reference checks are required. Experimental admission is not proof of binary equivalence.
A different compiler's IL or a foreign owner can refuse individual candidates.
No cross-mod effect ownership is changed. GCO03 does not optimize separately
registered anonymous feature event loops yet; GCO06+ remain separate work.

## Testing and device qualification
1. Run existing managed qualification workflow; the synthetic kernel tests cover
   fingerprint mismatch, no-op/base conflict, dispatch order and Guard isolation,
   dynamic module array replacement, viewport candidate parity and movement,
   cap-overflow fallback, opacity threshold, native-array fallback and cache eviction.
   These tests do not execute the actual G-Core assembly.
2. Install alpha.17, leaving G-Core unmodified. The one-time active preset
   applies automatically on 1.13.0/1.14.0. Check the startup report for the
   actual admitted and refused sites; requested does not imply applied.
3. Play with the combined active preset and follow a repeatable
   route: first warp to a large farm, repeated warp, autumn leaves, rain,
   tree-heavy areas, menus and day transition. Save or return to title. Send
   `gco-reports/gco-profile.json`, `gco-reports/gco-identity.json`, SMAPI log if
   available and the exact installed G-Core DLL for review. No console needed.
   The optional `cb_gco_status` command remains available.
4. For formal qualification, review target IL, set the exact reviewed fingerprint and qualify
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
- The alpha.17 active preset requests profiling and mutations; exporting inventory
  does not itself approve a runtime fingerprint. The private-game-reference and real-device
  qualification gates remain unchanged.
