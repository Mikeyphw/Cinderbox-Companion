# Alpha.9: SCO10–SCO14 / SVO01–SVO06 increment

Physical alpha.8: 704 hot split/name replays, 39,710 named rows, 160,382
literal hits, 112 admitted plans, 267 attempted subtree publications, 0
persistent failures; 4 loads (58.31, 69.95, 46.47, 52.47 seconds).
Last PBS binary deserialization 5,997.5 ms, read 3.4 ms, decompress 21.7 ms.
The cumulative CP timing counters represent all four loads, not one load.

## Implemented in this increment

* SCO10: process-local exact-input key memo, avoids repeated persistent SHA
  and long signature allocations on recurring branches; fresh copies are
  still built by the native constructor. Qualified unchanged original rows
  avoid redundant assignment; small alias checks avoid allocating sets.
  Exact qualified LoadPatch action and UpdateRate parsing reuse bounded
  positive enum results, retaining native invalid-value diagnostics.
* SCO11: context selection reads the current native changed-token/pending
  graph; previously admitted identities avoid duplicate type qualification
  and per-row atomic increments are aggregated. No cached token values.
* SCO12: shared immutable preparation plans across branch occurrences,
  stable source ordinals, fresh native mutable payloads. No shared live
  patch object, token result, context, condition or Include owner.
* SCO13: small leaf plans are hot-only until a repeat; larger plans can
  publish immediately; bounded worker retry after failed publication.
* SCO14: merge observed alternative branch bundles, skip subset rewrites;
  prior exact plans remain valid across alpha.8/alpha.9. No cache migration
  or deletion. Bounded hot key memo and merged-tree retention.
* SVO01: exact PBS 2.0.14 MVID capability gate, actual Harmony patch
  assembly ownership inventory, coexistence policy. Unknown versions
  retain native ownership and omit private metric reads.
* SVO02/03: typed once-bound delegates for native PBS benchmark getters,
  including actual read, decompression, deserialization and sync timing.
  PBS's own preloader and serializer JIT warmup retain ownership.
* SVO04: world reconstruction, location initialization, NPC, fix-problems
  and related phase attribution via existing PBS counters, without
  duplicating the PBS location index or reordering world mutations.
* SVO05: first SaveLoaded/DayStarted handler window per save load, in
  addition to cumulative CP09 counters; no skipping event handlers.
* SVO06: reserve final asset cache while PBS is present, regardless of
  mutable runtime setting; report actual PBS config and overlapping owners.
  Existing CP/SCO source and lexical caches remain separate and intact.

## Explicit outstanding implementation

SCO10/SCO12 do not yet flatten native runtime Include nodes or compile full
LoadPatch construction. SCO11 does not skip native token/condition evaluation.
SCO13 adds a reuse threshold, not a measured end-to-end savings controller.
SCO14 does not migrate or consolidate all prior cache directories.
SVO02–04 provide qualification/attribution, not a replacement deserializer
or speculative world reconstruction. SVO03 does not prewarm PBS serializer
methods a second time: PBS already implements its own warmup, and duplicate
warmup is not justified without evidence. SVO05 only attributes handlers;
SVO06 does not yet share snapshot payloads across mods. These are partial
overlay implementations, not full qualification of the roadmap.

SVO report is automatically written to qualification/svo-latest.json after
Ready, bounded to 16 loads. Stale PBS values are not labeled as complete.
No SMAPI commands required. Keep existing configuration and caches.
Physical activation, per-load phase comparisons and actual speedup pending.
