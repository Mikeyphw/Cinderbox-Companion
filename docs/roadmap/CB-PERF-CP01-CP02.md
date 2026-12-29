# CB-PERF CP01–CP02 — scoped Content Patcher profiling and token cache

## Source audit

The supplied ContentPatcher.dll identifies as 2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4.
Source anchor: Pathoschild/StardewMods commit b2d750f944dff2c0a540a02dd2af653b09e378c4.
Android reference anchor: Ekyso/SMAPI-For-Cinderbox 4.5.2.5. Do not substitute the desktop assemblies.

- RawContentPack.TryReloadContent reads content.json through IContentPack.ReadJsonFile<ContentConfig>.
- IncludePatch.AttemptLoad resolves its context and circular references, then calls ModContent.Load<ContentConfig>.
- Android JsonHelper.Deserialize uses JsonConvert.DeserializeObject<T>(json, JsonSettings).
- CP already indexes patches by asset/token and incrementally updates context; do not duplicate this.
- CP's existing Profiler integration measures ApplyLoad/ApplyEdit. CP01 adds root/include
  and JSON decode timings rather than replacing those measurements.

## CP01

At GameLaunched, require exact CP 2.9.1 source build identity, exact method signatures and
absence of foreign Harmony owners on the three targets. On a failed patch, disable and
unpatch only our own hooks. Scope is per-thread and restored in a finalizer on exceptions.
No closed generic method is patched; the hook is the non-generic JsonConvert overload,
with an exact ContentConfig type check and root/include call scope. Other mod JSON parses
are not intercepted. Counter snapshots include root/include inclusive time, parse time,
cold-admission overhead, cache hits/misses/writes/bypasses/failures. Root and include
times may overlap, so they should not be summed as total startup.

## CP02

The experimental persistent cache stores bounded raw JSON token trees, not parsed
mutable ContentConfig instances or resolved patches. The original parser is authoritative
on cache misses. Use the actual SMAPI serializer settings for candidate replay, compare
serialized model representation against the original, and admit only matching results.
This equivalence check is not proof of all private model semantics, so replay is opt-in.
Calls with unknown/nondefault serializer settings, duplicate exact property names,
invalid/unsupported tokens, malformed, oversized or corrupt cache files use original
SMAPI parsing. SMAPI's normal error and curly-quote handling are preserved.

Identity includes exact UTF-16 source content, CP/SMAPI Toolkit/Newtonsoft MVIDs, CLR
version, cache schema and culture. Each cache file is checksummed and bounded. Writes use
temporary files plus atomic replacement; old entries are pruned within a 64 MiB / 256
entry budget in the single game process. Every hit reconstructs a fresh token graph and
model. Cache content is only pack JSON, not save data or resolved token state.

Include files use the same cache if they go through the verified CP/SMAPI JSON path.
The actual include graph, dynamic token conditions, precedence, migrations, file lookup,
invalidations and circular-reference handling always remain with CP. Compiling or
persisting a resolved include graph is deferred until correctness can be proven.
Warm-load savings are not assumed: the source still must be read and hashed, token
reconstruction and typed deserialization still cost time, and cold admission adds work.
Measure on the physical device before enabling replay by default or expanding the
supported source versions.

## Operator contract

- Default config ContentPatcherMode = Profile (no replay or cache writes).
- cb_cp_status: schema-versioned JSON metrics in the SMAPI log.
- cb_cp_mode profile|replay|off: persist requested mode; restart game to profile/replay
  initial content loading. Off avoids installation on next launch.
- Replay is refused if UltraSmooth/PureBinarySave is detected by name or if another owner
  patches any scoped target. A running adapter detects new owners before serving a replay.
  Test with overlapping optimizers disabled in a separate profile. Exact ownership mapping
  and coexistence are follow-up work.
- Cache files live under CinderboxPerformance/cache/cp-v1; removing that directory with the
  game stopped is safe; no original assets are changed.
- Managed dependencies (SMAPI, Toolkit CoreInterfaces, Toolkit, Newtonsoft, Harmony)
  are compile-only, extracted from the same pinned Android release. Never package them.

## Qualification

Hosted build runs typed-cache tests using the pinned Newtonsoft assembly, plus existing
managed adapter tests, source contracts and archive checks. Local source tests alone do
not validate compilation. Device qualification must verify exact version admission,
root and include hook counters, normal invalid JSON errors, two cold/warm runs, changed
pack byte invalidation, dynamic include changes, removed/disabled packs, reload, duplicate
keys, and coexistence refusal. Record time distribution and memory using Ridgeside and
East Scarp. No performance gains claimed without physical measurements.
