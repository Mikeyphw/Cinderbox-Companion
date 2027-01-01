# CP11 — scoped recursive Include lexical structure (0.11.0)

## Motivation and boundaries

Test B2 confirmed 1,191 positive JSON hits, 31 known negative hits, 40.71 ms
admission time, and zero new cache records. Recursive Include inclusive time
remained 149.92s, and DSV dominated the slow self-time sample. This overlay
targets repeated lexical construction inside qualified recursive LoadPatches,
not the entire Include duration. Cache keys for CP10's persistent JSON codec
are unchanged. No evaluated token, patch, validation result, asset, migrated
model, content-pack context or game object is cached by CP11.

## Implementation

- Opt-in `ContentPatcherIncludeStructure` requires the CP10 lexical adapter and
  a restart. Disabled by default. CP10's non-generic LoadPatches scope retains
  normal recursion and exception restoration.
- Exact CP 2.9.1 build and module identity, exact ParseBits signature and
  concrete lexer shape, live foreign-owner guards at LoadPatches entry.
- Before patching, compare actual original lexer results with fresh
  reconstructed results for representative literal, implied, nested,
  empty, whitespace, separator and named argument inputs. Refuse on mismatch.
- Simple unambiguous literal/name paths avoid the lexer queue and normalization
  machinery. Other successful original results can populate an immutable
  session-local ordered descriptor tree keyed by raw text, implied-braces and
  trim flags. Unknown containers, types, exceptions and oversized plans
  remain original. Reconstruct a fresh CP LinkedList and every lexical token
  on each hit; input null vs empty, order, exact text and implied flags retained.
  CP's normal lexical migrations can mutate the reconstructed nodes freely.
- 2,048 plans / 8 MiB estimated descriptor cap, 4,096 raw chars, 128 nodes,
  depth 16. Bounded LRU with clear on stop; no filesystem IO.
- Independent structure counters (fast, hits, misses, stores, rejected,
  failures, original calls/time, replay time, capture time, bytes, evictions)
  in CP09, CP07 and status reports. They measure local lexer work, not entire
  Includes. Cold capture/reconstruction could offset savings; device data is
  needed. CP11 does not change CP10 JSON replay, unload, reload, conditions,
  patch order, migration, token validation, circular detection or asset writes.

## Device Test C

Keep B2's mod list, save, native settings, JSON cache and existing config.
Change only this field in Cinderbox Performance/config.json, or enable the
"Reuse Include lexical structure (CP11)" GMCM toggle:

```json
"ContentPatcherIncludeStructure": true
```

CP10's existing `ContentPatcherIncludeOptimization` must stay true. Restart,
load the same save, collect the CP09 after-day-start report and SMAPI log.
No console interaction required. Compare `includeMetrics.structureMetrics`,
`structureReason`, slow Include rankings, cumulative Include time, context
phase times, error categories, and asset request consistency against B2.
Repeat if possible; use the toggle off for a matched control run with the same
binary. Do not delete the warm JSON cache. CP07 has a named cp11 scenario
against cp10 only; both require other adapters off and formal CP07 capture.
Asset-name fingerprints are observational, not proof of value equivalence.
