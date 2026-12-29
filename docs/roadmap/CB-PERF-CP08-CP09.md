# CP08–CP09 — optimizer coexistence and detailed profiling (0.9.0)

Based on the December 29 Android log: 562.2 seconds initializing 342 locations,
10.3 seconds deserializing the save, and further minutes spent after the game
entered playing mode. The prior global hint blocked unrelated CP adapters.

## CP08 compatibility

Package-name hints remain diagnostic. The qualified JSON targets, each evaluation
target, texture guards, and map guards independently refuse foreign Harmony
owners. Existing CP build, method signature, exact MVID, IL pattern, semantic
and live conflict checks remain required. Only CP09's exact observer methods
are transparent to these guards; unrelated owners are never unpatched.
Each adapter reports its target ownership and admission reason through
`cb_cp_status` / `cb_perf_status` and CP07/CP09 reports.

Ultra Smooth's condition and PatchManager hooks can block the corresponding
CP03/04 targets without blocking unrelated JSON/map/texture adapters. This
does not assert that any particular third-party release is compatible outside
the inspected targets. PureBinarySave's separate final-asset snapshot layer
is not a verified shared cache protocol: CP05 is conservatively reserved when
PureBinarySave is detected, even if its cache is disabled. No files in another
optimizer's cache are touched. Optimizations remain off by default.

## CP09 capture

In GMCM, enable **CP09 detailed profiling → Record detailed loading profile**,
save, restart, load the same save, and wait until day-start completes. Report:
`Mods/CinderboxPerformance/qualification/cp09-*.json`. A bounded report is
checkpointed at SaveParsed, locations-loaded (when exposed by SMAPI), this mod's
SaveLoaded callback, after day-start on the next one-second update, and return
to title. The manual `cb_cp_profile` command checkpoints current measurements.
Each report is atomically replaced; up to 24 CP09 reports are retained.

Measurements include:
- CP context, token text and condition methods; patch context, include, data
  edit application, source image loading, map merge and warp methods; asset
  request dispatch (not full asset loading).
- CP pack UniqueID, index path and resolved asset name where available.
- World initialization, location reload and morning setup when a unique
  concrete non-generic game method is found.
- Concrete registered SaveLoaded/DayStarted methods discovered from the pinned
  Android SMAPI registration lists at launch and SaveParsed, attributed to
  their registered mod IDs.
- Asset-ready and invalidation counts, load-stage wall-clock milestones, and
  CP01–06 adapter/cache counters and admission/ownership snapshots.

Timing is inclusive wall time, not CPU time or additive exclusive time.
Nested calls overlap. Generic CP Edit/Load and generic SMAPI events are never
patched (Mono generic sharing); generic handlers, multicast handlers, ambiguous
shared methods and late registrations not seen at discovery are not measured.
Handler method calls outside event dispatch can contribute to their rows;
the SaveLoaded checkpoint can occur before subsequently registered handlers
run, so prefer the after-day-start snapshot. Failed discovery or unsupported
signatures are reflected in coverage, and a missing row is not proof of zero
cost. Harmony prefix order/other optimizers may skip observations. No event
registration is modified, no originals replaced, and no exceptions suppressed.
The opt-in recorder does add overhead (particularly token and patch-context
hooks), so CP07 comparisons reject runs with CP09 enabled. Aggregate storage
is capped at 2048 distinct keys plus an overflow count, with bounded names
and a 1024 handler discovery cap; no per-call file writes.

## Qualification

Hosted managed test suite checks the exact observer classification, unknown owner
refusal, concurrent bounded aggregation/overflow, GMCM wiring and default-off
behavior. Source checks preserve non-generic, passive and independent admission
contracts. Actual pinned Android Harmony installation, handler discovery, and
performance/correctness with Ultra Smooth and PureBinarySave remain device gates.

Use the same save and mod configuration for two runs, first with third-party
optimizers as currently configured and then (if desired) with only individual
overlapping features disabled. Compare CP09 reports to choose CP10–14 targets.
Do not benchmark speed while CP09 instrumentation is enabled.
