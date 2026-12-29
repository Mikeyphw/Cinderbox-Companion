# CB-PERF CP03 and CP04 — runtime evaluation optimizations

User-corrected overlay scope; previous session include cache is retained as CP02 addendum.
Source anchor: Pathoschild/StardewMods b2d750f944dff2c0a540a02dd2af653b09e378c4 (CP 2.9.1).
The supplied DLL was independently inspected: SHA-256
5203af255c6a826a598470a642e0eb488fd943196354f79fe05fcd08bf6c941f,
MVID d26326d5-5063-4482-a4b9-474ca1d7f1b1. The exact method IL contains
the Condition.Any at 0xBF, token ToArray/Join at 0x100/0x110,
pending Contains at 0x287, and loader Where/OfType at 0xA0/0xA5.
The MVID is also required for experimental CP03/CP04 admission.

## CP03: condition and token expression processing

- Condition.UpdateContext currently builds a bound predicate for each value-set
  intersection. Replace the exact lambda/Any sequence with a direct short-circuit scan
  using a once-bound open CurrentValues getter. Read the current set per enumerated
  value, not a cached result. Keep CP normalization, readiness, updates and state.
- TokenString.TryGetTokenText currently materializes a string array before joining.
  Replace the exact single-use local ToArray/string.Join sequence with streaming join
  of the same enumerable. Preserve order, null/empty elements and separator. Unknown
  collection implementations retain original materialization semantics.

## CP04: patch evaluation/allocation

- PatchManager.UpdateContext snapshots PendingPatches to an array, clears original
  and repeatedly searches the snapshot for each patch. Replace exactly the one
  Contains on that immutable local snapshot with a lazily built weak-key hash index
  for 32–131072 entries. CP built-in patch types use default stable equality; use
  default HashSet equality, preserve small/oversized linear scans. No index crosses
  snapshots or pins old patch graphs. Extra O(n) memory trades for avoiding O(n²)
  membership checks on large initial loads. The queue and invalidation stay unchanged.
- PatchManager.GetCurrentLoaders creates separate Where and OfType iterators. Fuse
  the exact adjacent calls into one lazy iterator, running the predicate before type
  filtering on all elements, preserving enumeration order and locale checks.

## Admission and controls

Independent opt-in preferences: `cb_cp_eval expressions on|off` and
`cb_cp_eval patches on|off` (restart required). Both default off, independent
of CP02 replay. Exact CP version, signatures, no known overlap or foreign Harmony
owners, and unique IL matches are required. On mismatch, do not rewrite the method.
No closed generic methods are patched, no third-party token results cached,
no change to patch ordering, readiness, token validation, conditions or save state.
Report per-target status and cumulative operation counts in `cb_cp_status`.
Physical Android IL matching and Harmony runtime behavior still need qualification.
Managed tests exercise helper semantics and compiler-shaped IL matching on fixtures,
not live CP. Compare counts, load/update timings and memory on large packs; no FPS
or latency gain is claimed before measurement.
