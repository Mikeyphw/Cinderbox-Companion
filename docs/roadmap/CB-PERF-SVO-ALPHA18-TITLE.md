# Alpha.18 title-screen serializer preparation (seven-overlay WIP)

Base: alpha.17, commit 2ea243d95ef5ce2f067ecfcaf7c6b01ed3d644d6 (PR #128). The complementary CP interoperability work is documented in CB-PERF-CP-INTEROP-ALPHA18.md.

- SVO03-HF04: initial snapshot on worker, bounded assembly-load and serializer-registration inboxes, incremental discovery.
- SVO03-HF05: one cooperative, low-priority worker; at most four discovery steps, one XML name chunk, four JIT admissions per slice; soft 25 ms slice, title-only scheduling. On load, cancel further speculation without waiting for compilation.
- SVO02-HF04: generated-reader metadata/IL screening off game thread; one independently shape/ownership-validated Harmony publication per title second, on game thread only. A publication exceeding 16 ms disables further publications for the session.
- SVO10-HF01: bounded successful single-handle JIT ledger, shared between qualified PBS and Ultra Smooth native callsites and speculative preparation. Native callers retain native fallback; concurrent in-flight calls never wait on a custom completion gate. Unknown/generic/unqualified methods preserve native execution.
- SVO02-HF05: independent private XML name-table atomization, generation/revision-checked publication; cancellation or invalidation discards unfinished work.
- SCO04-HF06: per-phase counts, totals, maxima, queue/registration state, and idle update unsubscription. Load reporting subscribes only while awaiting a completed load report.
- PERF-HF01: independent SerializerWarmupEnabled configuration (default true; restart required), adaptive cooldown; >50 ms JIT or >100 ms metadata triggers backoff, three slow operations of either class or one >250 ms opens the session breaker.

No live game objects, deserialization, or Harmony mutations are run on the worker. A single CLR JIT call cannot be interrupted, and initial Harmony publication may exceed the budget; the breaker prevents repeating slow speculative publication. The one-second title coordinator remains installed to notice late registration. Existing save/caches are not reset and the alpha.17 CP/GCO features remain intact.

## Device qualification

Replace only Cinderbox Performance (no duplicate copy), preserve configs and saves. At title wait for at least 60 seconds; run cb_perf_status before and after. Load the usual save, play normally, change days, return to title, wait and run cb_perf_status again. Compare title slow-event warnings against the 1,172 ms prior worst tick and inspect warmup phase maxima, circuit state, idle subscription state, shared JIT hits and cancellation. Repeat with SerializerWarmupEnabled false only if needed to isolate remaining overhead. Preserve full SMAPI-latest.txt and performance reports. Hosted CI and real-device timing are not yet qualified.
