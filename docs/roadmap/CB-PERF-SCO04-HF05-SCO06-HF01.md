# SCO04-HF05–HF07, SCO05-HF01–HF02, SCO06-HF01 — 0.13.0-alpha.5

Alpha.4 phone evidence: 829 persistent plans, 879 documents, 34 template replays,
38.9 s background analysis work, 130 report writes. SaveAddedLocations to Ready
76.58 s vs alpha.2 73.36 s; nested Include timings increased to 198.48 s. These
are historical sessions, not an isolated benchmark.

* HF05: suspend background analysis during the initial title/save load and
  subsequent non-Ready load stages; resume on DayStarted only. Require two
  seconds since native JSON activity and no in-flight native read before
  taking another job. An already started bounded job may finish. Phase
  reporting remains asynchronous. This favors gameplay over complete analysis
  at the SaveLoaded checkpoint.
* HF06: exact-source completion history bound to path, runtime and root flag;
  skip repeat successful nonroot/large-root work, invalidate on edits, retain
  small-root second-use admission. Memory-first plan reads, bounded SCO
  negative lookup history for missing artifacts, cleared on successful writes.
* HF07: latest report writes are rate-limited to one per ten seconds; explicit
  phase/manual reports remain independent. Latest is refreshed once work drains,
  subject to that interval. No recurring new main-thread tick callback.
* SCO05-HF01: parity-qualified and economically admitted CP-baseline and
  compact-to-template promotions now persist the actual parsed template in the
  existing v4 envelope. When available, retain the qualified compact fallback.
  Each replay still produces a fresh native model. Old keys and files remain
  readable; no cache flush, migration, or content-pack rewriting.
* SCO05-HF02: build fresh native index arrays without Concat/ToArray iterator
  allocation, via uniquely matched IL in the pinned CP LoadPatches method.
  Enabled only with SCO replay and qualified CP10 lexical adapter. No patch
  instance reuse or skipped migrations, conditions, validation or ordering.
* SCO06-HF01: memoize CP's native immutable dependency-name union returned by
  PatchManager.ResolveTokensUsed for small exact ordered input sets, separately
  for each weakly referenced ModTokenContext. Guard exact runtime and Harmony
  ownership, exact invariant-set implementation, and all four local/alias/
  dynamic-token registration/removal methods. Clear before and after mutation
  (including exceptions), prevent caching during nested mutation, and reject
  stale in-flight results. No cached token values, readiness or provider calls.
  Unknown CP versions fall back. Native CP may already cache individual
  dependency sets; this optimization targets the combined union, not values.

The two native optimizations are deliberately narrow; they do not eliminate
all recursive Include construction/evaluation. Actual CPU economics, live
Harmony activation and gameplay parity remain phone qualification items.

## One ordinary gameplay test

Install the alpha.5 DLL and manifest over the existing mod, leaving config.json,
cache/cp-v1, cache/sco-ir-v1 and cache/sco-compiled-v1 untouched. Keep the same
save and native Cinderbox options. Launch, load the save, and play normally for
a few minutes so background work can run. Return to title or close normally
afterward. Send SMAPI-latest.txt, the new qualification CP09 JSON, and
sco-reports (especially sco-latest.json). No commands or cold-cache test needed.
Compare persistent disk hits, completed history hits, templateDiskStores,
templateDiskHits, runtimeDependencies, patchIndexCopies, workerMs, reportWrites,
save-stage wall time and existing errors. A cold miss/late report is not a
failed save or proof of speedup.
