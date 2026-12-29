# CP09-HF01–HF04 (0.9.1)

Cumulative local source change on CP08–CP09, no publication.

## HF01 — stop the CP07 observer from stuttering
The device log showed recurring OneSecondUpdateTicked warnings from the CP07
heap probe. Remove the periodic subscription and all GetTotalMemory calls.
Use the last completed GC heap size at checkpoints, not a live heap walk.
The report explicitly identifies this measurement; compare only matching
measurement methods. The recorded maximum is a checkpoint maximum, not a
continuous heap high-water mark. Rendering and warp counters remain passive.

## HF02 — bounded independent profiling
CP07 and CP09 now atomically write immutable cumulative snapshots through
independent background writers (one in-flight and one latest pending per
writer). Intermediate checkpoints may be coalesced. Returning to title
queues the final checkpoint; do not kill the process immediately afterward.
Retention is per report family. CP09 captures primitive timing counters and
asset names before queueing; sorting, hashing, serialization and disk writes
are on the worker. Patch pack/index attribution uses a weak-key cache.
The 2048 detailed rows are partitioned across phase categories, including
reserved SaveLoaded, DayStarted and world budgets. Phase counters retain
all calls, inclusive durations and errors, including overflow. Timings
are inclusive and must not be summed across nested hooks as wall time.

## HF03 — JSON admission
SMAPI 4.5.2.5 SCore.RunInteractively adds ColorConverter, KeybindConverter,
PointConverter, Vector2Converter and RectangleConverter to the shared
Toolkit JsonHelper. The previous matcher expected only the default
SemanticVersionConverter and StringEnumConverter. Admit the exact original
default sequence or the exact pinned SMAPI core sequence, with identical
settings and converter properties. No arbitrary converter/global factory
is called for admission. The cache key is versioned and includes the
runtime SMAPI MVID, profile and cultures, so old entries cannot replay
under the expanded contract. Cold authoritative parse/model parity and
ownership checks are retained. Report admissionReasons, coreSettingsQualified,
and existing hit/miss/write/failure counters. Global settings factories,
unknown settings/converters and unpinned core builds remain refused.
First cold run can be slower because the existing parity/write path runs
for admitted sources; compare subsequent warm runs.

## HF04 — native launcher compatibility
Inspect AndroidPaths runtime flags (raw-file cache, event profiler,
performance logging, threshold) supplied by the main launcher before
SMAPI starts. Read additional known launcher configuration only when
exposed by the launcher assembly, never scan storage. Observe exact
native animal-update and delayed-action Harmony patch types, separately
from runtime flags/preferences. Unknown is not disabled. Include this
launch snapshot in CP status and qualification; compare runs only with
matching native configuration evidence. No native settings are modified,
no native hooks removed and no overlap guard is relaxed. Event profiling
and performance logging are diagnostics, not accelerators. For clean
benchmarks hold native settings constant and disable CP09 for CP07.
The raw-file cache works at a different layer; CP JSON replay and patched
asset cache still have their prior independent ownership/parity guards.

Source evidence: Ekyso/SMAPI-For-Cinderbox tag 4.5.2.5,
src/SMAPI/Framework/SCore.cs and src/SMAPI/Mobile/AndroidPaths.cs;
Cinderbox v0.8.1 APK managed metadata and config labels.

## Qualification
Run the existing managed package/test pipeline on the pinned reference
assemblies, then on device use cb_cp_status and cb_cp_profile and return
to title. Confirm CP07 no longer emits periodic OnSecond warnings; CP09
phases retain world/event rows despite patch-context overflow; JSON
admissionReasons explain any exclusions and warm replay records hits;
native configuration is reported with evidence versus unknown.
No managed binary or device timing claim until that qualification runs.
