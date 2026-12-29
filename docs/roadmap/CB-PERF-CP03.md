# CB-PERF CP02 addendum — repeated include session cache

Originally implemented under the CP03 label. The corrected CP03 scope is condition and
token-expression processing; see CB-PERF-CP03-CP04.md. The session cache is retained as
a cumulative CP02 enhancement.

## Scope

Audited ContentPatcher 2.9.1 (Pathoschild/StardewMods b2d750f944dff2c0a540a02dd2af653b09e378c4),
especially IncludePatch.AttemptLoad and UpdateContext. CP already unloads previous
patches when a context changes, checks conditions, resolves paths, rejects cycles and
validates secondary fields. A cached resolved include graph could skip all of these;
The hot cache deliberately does not short-circuit them.

Add a session-only LRU of verified raw include token trees as a tier above CP02.
Only the existing exact scoped JSON hook for an include can use it, and only under
Replay mode. Compute the same source-content/runtime/culture key, so changed source,
changed token-selected include path with different bytes, and different serializer
identity cannot hit a stale tree. The original file lookup and read still take place.
First promote only after reading a checksum-verified CP02 disk entry, before handing
the independent token to the serializer. Every warm hit creates a fresh deep clone,
preserving CP's ownership and mutation of its model; no resolved patch, pack, context,
path or save data is retained. Failed replay drops the hot entry and uses the original
parser. An initial cold parse still uses CP02 admission.

The default retained hot-cache budget is 8 MiB estimated node/string cost and 64
entries, with least-recently-used eviction. Actual CLR memory will vary; transient
clones are not included in the estimate. This is an opt-in optimization via Replay;
the default overall mode remains Profile. Disabling Replay, a detected overlapping
owner, stopping the adapter or disabling the hot tier clears retained entries.
No source edits, extra threads, polling, new Harmony targets or cross-session RAM cache.

## Comparison and qualification

- `cb_cp_hot on|off` persists the RAM-tier preference (default on, only affects Replay).
  Off releases memory and leaves CP02 disk replay available.
- `cb_cp_status` retains prior metrics and adds includeParseCalls, includeParseMs,
  hotHits, diskHits, hotPromotions, hotEnabled, hotEntries, hotEstimatedBytes, hotEvictions.
  Counters are cumulative; compare deltas or restart between measurements.
- Dedicated managed tests check checked-disk promotion, independent trees, typed parity,
  identity/content changes, LRU count and byte pressure, unsupported/oversized entries,
  invalidation, and disable/re-enable.
- Device check: repeat dynamic includes and reload packs, compare disk-only vs RAM replay,
  verify unchanged cycle diagnostics and conditional behavior, monitor memory and load time
  on Ridgeside/East Scarp. No performance outcome is asserted without device measurements.

Resolved include graph compilation remains deferred. The hot cache optimizes repeated parsing,
not patch application or per-frame rendering.
