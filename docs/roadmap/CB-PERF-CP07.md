# CP07 — Ridgeside Village and East Scarp qualification (0.7.0)

## Scope and real inventory

`CP07-pack-inventory.json` is an aggregate audit of the supplied extracted archives
(Ridgeside Village 2.5.17 and East Scarp REMASTERED 3.0.9). Only CP components are
included in workload counts; companion SMAPI/FTM/CC components are inventoried but
not attributed to CP. No source JSON, images, map contents, save files or DLLs are
committed. The CP subtree hashes bind the inspected bytes.

| Workload | Ridgeside | East Scarp |
|---|---:|---:|
| CP components | 1 | 2 |
| Physical patch definitions | 1665 | 1889 |
| Conditional patches | 859 | 807 |
| Token markers | 19561 | 12555 |
| Include definitions | 43 | 116 |
| EditData | 1213 | 1178 |
| EditImage | 43 | 86 |
| EditMap | 225 | 185 |
| Static CP05 shape candidates | 173 | 190 |
| CP PNG files decoded | 1929 | 676 |
| Fully opaque PNG files | 47 | 26 |
| TMX maps parsed | 159 | 206 |

The analyzer detected two Ridgeside JSON files containing duplicate keys, one JSON
parse refusal, and three unresolved static include edges across both packs.
These are audit findings, not necessarily in-game errors. Dynamic targets, actual
condition matches, include multiplicity, CP migrations, per-patch rectangles, runtime
dictionary comparers and conflict guards remain unresolved by static analysis.
An entire PNG being translucent does not prove an individual patch slice is translucent.

Repeat locally:
```sh
python3 scripts/qualification/cp07_inventory.py "/path/Ridgeside Village" "/path/East Scarp REMASTERED" --output inventory.json
```
Pillow optionally decodes whole-file opacity; otherwise only PNG headers are checked.
The tool does not extract archives, execute mod code or modify pack files.

## In-game capture (no console)

1. Install Cinderbox Performance 0.7.0 and Generic Mod Config Menu.
2. In GMCM select **Cinderbox Performance**. Set the desired optimization settings,
   enable **Record qualification run**, choose **Cold** or **Warm** cache condition,
   and enter a route identifier (e.g. `rsv-town-route-v1`).
3. Save and fully restart Cinderbox. Use the same device, game and SMAPI versions,
   exact packs/dependencies, game settings, save snapshot, language and route.
4. Load the save. Follow the fixed route for the same duration (recommend 120 s or
   longer, with the same number of location transitions; avoid opening menus or leaving
   the game in the background). Return to title to finalize. One run per process.
5. Copy `Mods/CinderboxPerformance/qualification/cp07-*.json` to a safe location.
   The file is checkpointed at GameLaunched, SaveLoaded and ReturnedToTitle. Only
   the last checkpoint is complete. No console command is needed. Keep at least
   three independent runs per condition; the mod retains up to 24 recent reports.
6. Restore the same save snapshot rather than advancing in-game days between tests.
   For Cold runs, exit Cinderbox and remove only the performance mod's own
   `cache/cp-v1` and `cache/cp-asset-v1` directories if present; never clear saves.
   For Warm, prime that exact configuration first, then restart without deleting
   its caches. These labels are operator attestations, not enforced OS cache state.

The passive recorder tracks entry-to-GameLaunched (not full application startup),
SaveParsed-to-Ready (not the pre-parse portion), sampled managed heap, managed
allocations, collection counts, optional process CPU/RSS, rendered-event intervals and
warp-adjacent rendered-event intervals (not exact loading duration or GPU frame time),
asset-ready/invalidation activity, and existing CP01–CP06 counters. It performs no
asset loads or invalidations. Capture subscribes only when enabled, allocates fixed
histograms, caps asset names at 4096 and hashes them before writing. Reports contain
no save/player names or raw asset data. Startup and checkpoint I/O is not zero cost.
Run changes during capture invalidate comparative evidence.

### Matrix (per workload and cache condition)

| Scenario | JSON mode | Hot cache | CP03 | CP04 | CP05 | Texture | Map |
|---|---|---|---|---|---|---|---|
| baseline | Off | either | off | off | off | off | off |
| profile | Profile | either | off | off | off | off | off |
| cp01-02-disk | Replay | off | off | off | off | off | off |
| cp01-02 | Replay | on | off | off | off | off | off |
| cp03-04 | Off | either | on | on | off | off | off |
| cp05 | Off | either | off | off | on | off | off |
| cp06 | Off | either | off | off | off | on | on |
| combined | Replay | on | on | on | on | on | on |

Start with baseline and combined for each of Ridgeside, East Scarp and both; expand
to isolated cases if effects need attribution. Do not combine results across different
mod identities, cache labels, route IDs, warp counts or device/runtime contexts.
The comparator also requires at least three independent complete runs and at most
10% play-window duration variation, actual adapter admission at launch and finish,
and enough rendered-event samples. It rejects incomplete, invalidated and duplicate
run IDs. Use:

```sh
python3 scripts/qualification/cp07_compare.py /path/to/copied/reports --output comparison.json
```

## Correctness and qualification gate

Hosted tests exercise a synthetic 3,554-patch workload, persisted JSON token equality,
fresh replay graphs, source invalidation, CP05 edit and CP06 alpha/map parity
contracts, histogram/trace budgets, report atomic replacement, GMCM bindings and
comparison refusal cases. To perform additional actual-pack token parity locally on
a machine with .NET and extracted Android reference assemblies (packs stay local):

```sh
CP07_PACK_ROOTS="/path/Ridgeside Village:/path/East Scarp REMASTERED" dotnet run --project bridge/CinderboxPerformance.CPTests -c Release -p:SmapiReferenceDir=/path/to/android-refs
```

This optional test compares original Newtonsoft token parsing with the adapter's
persisted token graph; it does not execute CP context or render assets.

Real Android correctness gate (perform baseline and combined with identical saves):
- Observe all target NPCs/dialogues/schedules, location transitions, warps and maps.
- Check map tiles/layers/properties, NPC-only warps, animated tiles and textures at
  the same weather, season, time and configuration. Capture screenshots/asset hashes
  using an independently available game inspection tool if possible.
- Repeat after changes to season/day/weather, pack configuration, pack version/order,
  and after another mod's asset edit; verify cache misses/bypasses and no stale data.
- Confirm optimizer conflicts refuse admission, corrupt cache files fall back,
  and a restart after turning switches off behaves like baseline.
- Review asset-name set hash mismatches and log warnings (matching hashes do not
  establish content equality).

CP07.1 inventory and CP07.2 benchmark infrastructure implemented. CP07.3 managed
contracts implemented; native asset-value equivalence and actual-pack managed replay
qualification require their respective environments. CP07.4 recorder is implemented;
actual Android runs pending. CP07.5 bottleneck tuning and CP07.6 final recommended
defaults remain gated on measured evidence. No optimization is enabled by default
and no performance claims are made from static counts or synthetic tests.
