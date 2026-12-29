# CB-PERF CP05 — persistent eligible patched-asset cache

## CP03–CP04 audit
All four scoped CP source/IL patterns, independent preferences, exact DLL gate,
conflict guards and status counters are present. The previous hosted tests did not
execute the rewritten IL. Add desktop CLR DynamicMethod execution for the condition,
join and loader fixtures, plus execution of the exact substituted pending lookup
operand. These tests do not execute Harmony detours or the full game. Android
runtime qualification and performance measurements remain outstanding.

## CP05 scope
Source anchor CP 2.9.1 b2d750f944dff2c0a540a02dd2af653b09e378c4 / MVID
d26326d5-5063-4482-a4b9-474ca1d7f1b1. ApplyEdits is a non-generic leaf of
EditDataPatch.Edit<T>. CP's request/asset selection, context, conditions, migrations,
target and locale, editor creation, patch priority/group ordering and IsApplied
bookkeeping remain untouched, as do other mods' edits. No generic method detour.

An eligible **patched-asset postimage delta** is persisted per CP patch invocation,
rather than skipping the entire asset pipeline. Restrict to exact root
Dictionary<string,string> with default/ordinal comparer; Data/, Characters/Dialogue/,
Characters/Schedules/ and Strings/ assets; one kind of operation (static string
Entries/deletions OR static string Fields with existing keys and valid indices).
No case-ambiguous keys, mixed operations, legacy FromFile, nested TargetField,
TextOperations, MoveEntries, mutable/unready values, custom callbacks, custom
serializer/converters, unsupported types, or overlapping Harmony owners. Other
assets (including textures, maps, typed Stardew data models) remain original.
No player/save objects are cached.

Fingerprint length-prefixed runtime/pack/target/locale/index/culture identity,
resolved static edits in order, affected preimages, comparer, delimiter. Unrelated
entries are intentionally excluded because replay only changes affected entries.
CP performs the original cold application; a warning capture callback keeps normal
logging but rejects admission on any warning. Compare observed output with the
restricted deterministic semantics before storing ordered mutation postimages.
Read checksum/identity-verified persistent payload, validate all mutation keys,
shapes and live preimages before applying; preserve original mutation order and
dictionary identity, never Clear or replace the full data asset. On preflight,
cache I/O or admission failure, retain original behavior. No retry after writes.

Reuse the existing checksummed binary token store in a separate cp-asset-v1 directory
(64 MiB, 256 entries, 8 MiB per entry; bounded input fingerprint and 4096 operations).
Skip tiny edits (fewer than four operations and fewer than 4096 relevant string characters).
No writes on hits. No claim of speedup: reflection, source hashing and disk I/O
may exceed original work for small edits; device benchmarks determine suitability.

## Operation
- `cb_cp_assets on|off` is independent and defaults off; restart to apply.
- `cb_cp_status` and `cb_perf_status` expose activation, hits, misses, writes,
  bypasses, rejected admissions and errors.
- Stop the game before deleting CinderboxPerformance/cache/cp-asset-v1 to reset.
- Test cold/warm loads, base and preceding patch edits, changed packs/conditions,
  warning/error paths, reload, locale, mod overrides, and compare actual load duration
  and allocation on the target Android device. CP05 tests cover binary persistence,
  order, mutation isolation, preimages, malformed output, case/comparer, and field parity.
