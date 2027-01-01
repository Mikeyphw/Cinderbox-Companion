# SCO alpha.7 — DSV-focused physical follow-up

Input: alpha.6, DSV 6.2.2, CP 2.9.1, 27 mods / 2 content packs,
after-day-start report cp09-20261230-153655-b535e12d. SaveAddedLocations to Ready
18.74 s; CP first UpdateTicked 60.85 s; DayStarted 22.69 s; worst DSV
Include 17.00 s inclusive (0.11 s self); JSON Include parsing 3.08 s.
Timings overlap; do not add them or claim a controlled comparison to larger profiles.
Dependency measurements: 2973 hits, 1471 native calls (74.48 ms),
5386.44 ms ownership inspection, 1342 evictions. Constant set zero hits.
Pinned CP source b2d750f944dff2c0a540a02dd2af653b09e378c4 audited.

* **SCO06-HF03:** native-first calibration (32 eligible resolutions), cheap
  native operations bypass cache/ownership checking entirely for the session.
  Expensive operations must pay for guarded cache access with at least a 2x
  margin; guard or lookup overrun trips a circuit breaker. No stale ownership
  lease across transactions. Native calls after refusal are counted as bypasses,
  not timed on each call. Guard and lookup costs reported separately.
* **SCO06-HF04:** two-observation admission; bounded per-context history,
  grow capacity from 128 to 1024 within fixed 512 KiB entry budget; preserve
  prior weak context and mutation epoch safety. Cheap lane stays native.
* **CP12-HF02:** for repeated lexical structures retain conservative matching
  native timing; four samples independently for direct-array and list replay,
  then refuse economic losers. Negative history suppresses recapture for
  that key/flags; no persistent format change. Timing samples observational,
  not proof of profit. Keep qualified simple-literal shortcut.
* **SCO05-HF04:** match ParseBits -> ToArray in native TryParseCondition and
  TokenParser.TryParseString and produce fresh lexical arrays directly from
  qualified lexical plans; on misses native original parser and ToArray,
  without duplicate cache lookups. Stable condition-rank permutation plans
  preserve HasMod priority, selector invocation and authored order for ties.
  Unknown rank/large input use stable native ordering. Snapshot actual patched
  Harmony methods once per construction/validation boundary and inspect
  those guards only; no snapshot retained across independent calls.
  No flattening or skipping Includes, migrations, local scopes, author
  validation, log names, or repeated native patch occurrences.
* **SCO07-HF01:** native TokenParser.CreateTokenStringOrNull actually produces
  LiteralString for ordinary single literals; qualify exact LiteralString
  getters and retain exact TokenString lane. Non-null normalization delegates
  remain native. Record distinct eligibility and refusal classes.
* **SCO09:** within synchronous PatchManager.UpdateContext, memoize only the
  native immutable split of current ready text when normalizer is null;
  token evaluation/readiness and diagnostics still occur before lookup.
  Native changed-token index and pending set stay authoritative; qualified
  GetPatchesToUpdate selection uses fresh reference-identity results, union
  fast path for All, and avoids redundant native rate reads for already
  admitted exact CP patch types. Reads live rates and index on every call;
  unsupported/foreign patch types fall back. No cached live patch list, no
  skip of mutable token updates, no change to invalidation or event order.

All adapters require the exact CP 2.9.1 informational version and MVID (via
existing install gate); IL transforms require exact shapes. Ownership is
requalified at each synchronous boundary; a foreign owner visible at that
boundary refuses the lane. No cross-session cache format changes.

Test with existing alpha.6 DSV profile/config/cache: replace DLL and manifest,
one ordinary gameplay session. Check guardMs/economics; directArrays and
economicRefusals; conditionPlans; constantLiteralEligible/constantDynamicEligible;
contextSelection; Include self/inclusive, startup, save and DayStarted timings.
Physical perf/parity remains pending; no claim of measured speedup.
