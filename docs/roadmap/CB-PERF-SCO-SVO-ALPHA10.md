# Alpha.10 development candidate: seven hotfix lanes

Baseline: alpha.9 physical load with UltraSmooth 2.9.25 and SpaceCoreX
installed, 59.32 seconds; PBS raw deserialization 10.233 s, CP BasicInfo
26.182 s, disk 4.7 ms, decompression 19.3 ms. These timings are observational,
not a controlled comparison across mod/configuration changes.

- SCO10-HF01: correct the pinned CP 2.9.1 PatchType namespace. Add qualified
  constrained enum-name IL replacement for TokenString.UsesToken, retaining
  native unknown-value formatting. Full native recursive patch construction
  is still not compiled.
- SCO11-HF01: eliminate repeated rejected native rate lookups within a single
  synchronous selection, avoid rebuilding the full Harmony inventory in that
  scope, and use budget-admitted direct counters for unattributed profiler
  hot lanes. Native token values, condition state and timing remain live.
- SVO01-HF01: exact-version UltraSmooth/PBS helper arbitration; redirect the seven
  known registration callsites but cede only two exact CP prefix conflicts
  when the matching local replacement has installed; preserve all other
  foreign hooks and configuration.
- SVO02-HF01: expose actual preload readiness/count and mobile setting.
  PBS StartPreload and TriggerHoverPreload deliberately reject mobile mode.
  Incrementally JIT already-generated XML reader methods on the native
  title screen, never construct a serializer or read a save in advance.
  Foreground deserialization remains native; raw parser optimization is not completed.
- SVO03-HF01: share bounded successful single-handle PrepareMethod calls
  between exact PBS and UltraSmooth warmup helpers. Native generic and
  failed preparations remain native; do not skip the full JIT helper or its
  NPC initialization. SpaceCore serializer registration remains native.
- SVO05-HF01: suppress two qualified optional UltraSmooth helper calls
  (menu and daily NPC scheduling prewarm) with SaveOptimizerInterop enabled;
  retain actual SMAPI lifecycle handlers and persisted route cache.
  This may trade first menu opening or route-cache misses for shorter load.
  Disable SaveOptimizerInterop to restore native warmup behavior.
- SVO06-HF01: track invalidation epochs alongside PBS snapshot settings
  and actual Harmony ownership, plus native final/map restoration flags. PBS remains authoritative for its final asset and map snapshots. Fence stale speculative in-memory
  dictionaries using the exact PBS Clear helpers only after an observed
  invalidation; native restore and disk snapshots stay intact. No foreign
  payload sharing.

No cache schemas, source data, installed mods or external configs changed.
There is no approved device performance claim from these source changes.
This is a development candidate, not completion of all seven overlays.
