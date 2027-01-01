# CP10 — recursive Include processing (0.10.0)

Revised CP10 scope: accelerate recursive Include preprocessing. CP09 measured
many Ridgeside Village Include calls, including individual inclusive calls
over 2 seconds. Nested times include much more than lexical work, so this
overlay does not claim to remove those full durations.

## Implementation

- In the pinned CP 2.9.1 PatchLoader.LoadPatches invocation whose parent is
  an IncludePatch, use a thread-local, exception-restored scope.
- The exact default comma-split, trim and ignore-empty options are handled
  by an allocation-reducing literal splitter when CP would not lex the
  text (no comma or no opening token). Token-bearing lists continue using
  CP's original lazy parser; only fully enumerated successful lexical
  **strings** are memoized, keyed by exact text. Partial/failed/oversized
  results are not admitted. Returned sequences never expose cached arrays.
  Session LRU is at most 1024 entries and 4 MiB estimated retained storage.
  No persistent cache and no resolved token values.
- Cache only ContentConfig's reflection property metadata for the include
  field validation iterator. Read current field values and sequence
  contents each time, preserving original property order and warnings.
- Independent exact-MVID, signatures and Harmony owner gates for lexical
  preprocessing and validation, including generated iterator bodies.
  CP01/02 AttemptLoad/JSON hooks are untouched, CP09 observers remain
  transparent by exact identity. Recheck ownership at each recursive
  LoadPatches boundary and each include field validation. Other mods'
  patches are never removed.
- All content reads, existence checks, circular-reference checks, conditions,
  token interpretation, local/inherited tokens, migrations, names, index
  paths, patch construction, registration, asset invalidations and unload
  behavior remain authoritative CP operations.

## Enable and qualify

CP10 is disabled by default. GMCM: CP10 recursive includes → Optimize
recursive include processing; restart, or use `cb_cp_include on` and restart.
Status: `cb_cp_status` / `cb_perf_status` show `includes` with independent
lexical and validation admission, scopes, refusals, failures, literal splits,
hits, misses, stores, evictions, validations and estimated retained bytes.

For an isolated CP07 benchmark, use this mod's config.json:

```json
{
  "ContentPatcherMode": "Off",
  "ContentPatcherHotCache": false,
  "ContentPatcherExpressions": false,
  "ContentPatcherPatchEvaluation": false,
  "ContentPatcherAssetCache": false,
  "ContentPatcherTexturePatches": false,
  "ContentPatcherMapPatches": false,
  "ContentPatcherIncludeOptimization": true,
  "DetailedProfilingEnabled": false,
  "QualificationEnabled": true,
  "QualificationCacheState": "Warm",
  "QualificationRoute": "cp10-rsv-east-scarp"
}
```

For baseline change only ContentPatcherIncludeOptimization to false.
Hold native launcher accelerators and other mods/settings constant.
Disable native event/time logging for measured runs (diagnostic overhead);
keep the same save/route, restart completely each run and return to title
after at least 300 rendered frames and 10 seconds in-world. Repeat each
configuration at least 3 times. Use the same priming procedure and path.
CP10 itself uses session-only cache, so restarting clears it. CP07's Warm
label describes other caches and must match between scenarios.
For detailed attribution, separately enable DetailedProfilingEnabled,
set QualificationEnabled=false and collect CP09 (not a benchmark).
For HF03 validation separately use Replay+hot cache in a diagnostic run
and inspect admissionReasons, hits/writes and hotHits across priming and
subsequent runs.

The managed fixture tests literal split parity, lazy success/exception
handling, LRU, live field validation and configuration. The source suite
checks the guards and isolated CP07 admission; a partially admitted CP10
run is rejected. Pinned managed build, actual Android hook admission,
correctness and timing remain required before claiming a speedup.

## CP10-HF01–HF03 (0.10.1)

Test A reported 691 model-parity rejections and 515 writes with only 3 hits at its later checkpoint; admission took 53.43 s. Its 192-row Include quota overflowed 998 calls (208.28 s inclusive). These are observations, not post-hotfix speed claims.

- HF01: lazy one-scan index per cache instance, 8192 entries / 256 MiB on disk, shared positive/negative capacity, O(1) session LRU touches, bounded eviction and atomic publish. Reopen seeds LRU from file modification times (no read-time timestamp writes); no guarantee of concurrent multi-process ownership. Foreign files are not pruned. Old policy keys cannot replay.
- HF02: inspected the pinned CP model: `Enabled`, `When`, `LocalTokens`, and others are string-valued while `Entries`/`Fields` hold raw JTokens. Newtonsoft's text reader preserves lowercase boolean spelling on typed string reads, unlike JTokenReader. Replay now corrects that specific typed-read difference without changing raw tokens. Exact serialized model comparison remains mandatory on cold admission; unsupported or differing models fall back. Persistent rejection records apply only to exact source/runtime/settings/culture identity and definitive token-parse/model-parity rejection; no exception or I/O failure is memorized. At most 64 mismatches per session receive redacted structural classification. The previous 691 cannot be classified retrospectively, and typed boolean correction alone may not address all of them.
- HF03: CP09 retains independent top 64 inclusive and self-time Include observations, including overflowed rows, with pack, patch, asset, recursive depth and error flag. Self time excludes directly nested observed Include calls, not all descendant work. Inclusive totals may double-count nested time. Checkpoints use cached hook labels and counter-only adapter snapshots, rather than live Harmony ownership reinspection; CP07 and explicit status retain full inspection. `captureMs` measures synchronous snapshot preparation, not background writing or the whole SMAPI event. Existing phase aggregates and quotas are unchanged.

Qualification: repeat Test A with the same native settings and identical mod list/save; use two launches (cold then warm), collect latest CP09 reports and SMAPI logs. Compare `persistentCache.directoryScans`, `negativeHits`, `negativeWrites`, `admissionMs`, `diskHits`, `hotHits`, `captureMs`, `slowIncludes`, and `slowSelfIncludes`. Do not compare timings across differing mod sets. Physical Android qualification remains required.
