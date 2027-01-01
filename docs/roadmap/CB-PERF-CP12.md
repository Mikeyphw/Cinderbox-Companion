# CP12 — adaptive immutable Include JSON replay (0.12.0)

B2 reported 1,191 positive hits in 1,200 reads, 918 disk hits, 273 RAM hits,
853 promotions and 789 evictions. CP10 admission was 40.71 ms, but parsing
was 12.15s versus B's 8.7s. CP12 targets session cache churn and tree cloning;
it does not claim to reduce all 149.92s of recursive Include work.

- The opt-in adaptive replay tier replaces the legacy hot cache only in Replay
  mode on the pinned CP 2.9.1 module. CP11 can operate independently or together.
- Only checksum-verified disk entries seen again in the same process qualify.
  A bounded 4,096-key history protects the cache against one-shot scans.
- Store immutable ordered JSON scalar/events rather than mutable JToken trees.
  Fresh readers and deserialized models preserve isolation; unsupported scalars,
  excessive depth, size and event count are refused. Each candidate must match
  the legacy disk model's exact serialized output before future replay. The
  current call always returns its legacy result. A replay failure discards the
  candidate and falls back to the existing verified disk/original path.
- Grow from 128 to at most 1,024 resident entries, 8 to 24 MiB estimated tape
  storage, 4 MiB per candidate, depth 64, 400,000 events; bounded LRU eviction.
  These are estimates, not process RSS. Admission history is separately bounded.
- Persistent CP10 keys, checksum verification, negative records and cache format
  remain unchanged. No cache clear or SMAPI console command is required.
- Independent metrics: adaptiveReplay, adaptiveRequested, adaptiveMetrics,
  tapeQualified, tapeParityRefused, tapeFailures, tapeAdmissionMs, tapeReplayMs.
  Compare with hotHits, diskHits, hotPromotions, hotEvictions, parseMs and CP11
  structure metrics. Admission costs may offset warm reuse; device measurement
  is required before enabling by default.

## Combined CP11 + CP12 test C

Preserve the B2 config, save, mods, cache and native Cinderbox settings. Ensure
these fields in the existing configuration (do not replace the whole file):

```json
{
  "ContentPatcherMode": "Replay",
  "ContentPatcherHotCache": true,
  "ContentPatcherIncludeOptimization": true,
  "ContentPatcherIncludeStructure": true,
  "ContentPatcherAdaptiveReplay": true,
  "DetailedProfilingEnabled": true
}
```

Restart, load the same save and collect the CP09 JSON report after day start
and the SMAPI log. Repeat with both new switches false for a matched B2 control;
optionally isolate each switch if the combined run regresses. The standalone
CP07 `cp12` scenario compares against `cp01-02` (legacy hot replay), with the
other optimization adapters off. Mixed adapter settings are labelled custom.
