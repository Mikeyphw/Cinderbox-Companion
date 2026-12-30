# CB-UX08 — Compose library performance and qualification

**Status:** implementation and instrumentation present; Android measurements have not
yet been collected. UX08 was implemented before UX07; the cumulative UX10 branch includes both.
No publication, automatic device installation, or release authorization.

## Changes

- The ViewModel uses a cancellable, metadata-only production projection on
  Dispatchers.Default. A generation check and input check still fence publication.
  Cancellation checkpoints between stages stop superseded searches/group changes.
- The actual projection is shared with the synthetic benchmark, rather than a
  reimplementation in Python. Blank searches/all-type filters avoid unnecessary
  list copies, full grouped sorts are reused when possible, and hierarchy building
  does not recompute every matching mod's folder chain.
- Scroll anchor lookup uses a key-to-index map rather than a full row scan per
  idle position. Collapsed rows do not parse Nexus update keys; row presentation
  is explicitly immutable. Multi-source prerequisite/dependent closure traverses
  shared nodes once. Scope validation and desired-state metadata staging, and the
  profile overlay calculation, run off the UI dispatcher. Existing scope,
  instance, transaction, and generation guards are preserved.
- In-process inventory counters distinguish complete direct-display scans,
  scoped direct-display scans, strict inventory calls, catalog scans, manifest
  bytes read/reused, and scoped witness requests. Counters are diagnostic entry
  point/completed-work counts, not system-wide disk I/O or proof of all bytes
  touched. Android system trace counters and named slices exist only when tracing
  is enabled; no identifying metadata, path, or mod ID is recorded.

## Test matrix (explicit opt-in)

The existing debug AndroidTest target includes two classes. Heavy tests skip by
default. A test-only fixture uses 523 rows (192 framework mods and 331 content
packs), plus 1,000 and 2,000 rows with deep folder categories, update markers,
author grouping, configuration and warning indicators, and a four-node shared
dependency diamond.

| Workload | Samples | Meaning |
|---|---:|---|
| Warm/full, search, grouped, collapsed, pending projection | 100 each per size | Exact production CPU projection, after five warm-ups |
| Dependency gesture | 100 per size | Metadata/closure CPU only |
| Profile difference | 30 per size | Metadata/closure CPU only, not UI or durable store |
| Toggle callback → Compose SideEffect | 40 per size | Real compact row in synthetic lazy list; unchanged visible anchor asserted |
| Paced touch scroll | 8 swipes per size | Actual Window FrameMetrics, refresh rate and deadline, missed metric callbacks recorded |
| Cold direct fixture inventory | 1 at 523 | Private fixture manifest discovery/index initialization |
| Warm private cache | 100 at 523 | Actual manager warm-cache method; no new scan |
| Scoped preflight / commit | 20 each at 523 | Alternating one isolated folder's membership; separate from UI and durable queue |
| Memory | one sample per size/lane | Process PSS and Java used bytes, not isolated allocation peaks |

The fixture physical test owns a fresh app-cache directory and uses a wrapped
context with private journal and database directories. It does not reference the
real Mods root, root provider or Shizuku. It asserts a single move, correct
postimage, and zero full/scoped display, strict or catalog scan calls during the
20 changes. It deletes only its own fixture. The Compose harness uses the
production compact mod row and stable keys; it is not a full navigation/profile
screen benchmark. Synthetic timings are not full end-to-end latency or release
evidence.

## Run on a dedicated test target

Use a disposable emulator or dedicated test device with the ordinary debug APK
and matching debug AndroidTest APK. **Do not replace an existing production
Cinderbox installation with a debug build.** Installing APKs or running tests on
a physical user device is a separate, explicitly authorized operation. Build on
hosted CI or a desktop Android SDK, not a heavy Termux build.

```bash
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest --no-daemon --max-workers=2
# After intentionally installing the matching APKs on the isolated target:
RUN="cbux08-$(date +%s)"
adb shell am instrument -w -r \
  -e cbux08 true -e cbux08RunId "$RUN" \
  -e class com.sdvsync.qualification.CbUx08ProjectionDeviceTest,com.sdvsync.qualification.CbUx08ComposeDeviceTest \
  com.sdvsync.test/androidx.test.runner.AndroidJUnitRunner > "$RUN.raw.txt"
python3 scripts/devtool/cbux08_evidence.py "$RUN.raw.txt" --run-id "$RUN" --report "$RUN.json"
```

If the app/test ID differs in your build, verify the installed instrumentation
with `adb shell pm list instrumentation` and use the matching isolated runner.
The validator refuses missing/duplicate chunks, mixed run IDs, failed or partial
test results, changed anchors, and unexpected full inventory reads. It returns
raw-record-derived p50/p95/p99/max, counts, memory and scan evidence. A complete
synthetic run never sets physical qualification or release authorization to true.
Nearest-rank p99 from small samples is effectively the maximum; repeat runs to
increase confidence. Frame callback loss is not interpreted as frame drops;
deadline misses are separate, and when the platform provides no deadline the
refresh-period budget is used. A low sample count or callback loss requires a
repeat.

## Physical-device follow-up (UX10)

On the user's Android 16 device, with explicit approval and a backed-up qualified
installation, collect at least two independent runs for each relevant provider
and library shape. Record build SHA/APK identity, Android/device model, refresh
rate, battery/thermal condition, storage and provider, fixture size, cold/warm
state, per-gesture start/visual confirmation/physical settle timestamps, and
Perfetto frame timeline (actual presentation, jank and missed frames). Include
process PSS/peak estimates, storage I/O and the CBUX08 trace counters. Do not
record personal paths or actual mod names in shared evidence.

The production trace names are CBUX08:libraryProjection, CBUX08:stageMembership,
CBUX08:stageProfile and CBUX08:physicalDeployment. Staging and deployment slices
are not pixel-level feedback. Compare actual frame timeline and visually
confirmed switch/profile changes separately; a cold scan is not a warm open.
Verify warm navigation, single/rapid toggles, folder collapse/expand, selection,
search, A→B→C profiles, manual mode, paused/interrupted/recovered deployment,
external changes, direct and configured provider lanes, and game compatibility.

| Real target | Roadmap budget |
|---|---|
| Visible toggle feedback | <50 ms |
| Warm cached list | <200 ms |
| Profile selection feedback | <100 ms |
| Single folder rename | <300 ms on healthy storage |
| Scroll | stable 60 FPS where hardware permits |

Report p50/p95/p99 separately; the evidence validator uses p95 as a **proxy**
threshold for synthetic commit, private warm cache and isolated rename commit.
The diagnostics flag >5% late frames for investigation when at least 120 measured
frames exist and no metric callbacks were lost. This is a diagnostic heuristic,
not a declared roadmap release threshold. Do not claim device qualification or
60 FPS from debug fixture timing alone.

**Renderer decision:** retain Compose and measure first. Only prototype
RecyclerView + DiffUtil if repeated physical traces identify persistent rendering/
layout/recomposition jank after the narrow projection and stable key fixes.
Compare the prototype against identical row content, gestures, data, device and
scroll workload; switching rendering implementations without evidence is not
part of this overlay.
