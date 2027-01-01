# Alpha.12 — cumulative PR #128

Baseline alpha.11 physical run: PBS 52.96 s total, CP BasicInfo 23.27 s,
XML deserialization 9.65 s; DSV Include 1.4 inclusive 15.30 s. Preserve
existing configuration and cache schemas; no foreign cache files removed.

- SCO10-HF03: compile the native AggregateContextual child attachment loop
  for exact Condition[] in qualified recursive Include scopes. Individual
  native Add calls, order, null/duplicate behavior, local contexts and mutable
  patch object identities remain native. This is an additional graph
  construction component, not a wholesale compiled replacement of CP's
  PatchLoader.LoadPatch or inheritance algorithm. Scope admission shares
  the existing Include ownership snapshot for validation.
- SCO11-HF03: memoize the exact native Token.GetValues result for CP-owned
  ManualValueProvider, immutable backing snapshot and native EmptyInputArguments.
  The provider identity and actual immutable dependency version are the keys;
  nested updates get separate bounded memos. Argument-bearing tokens,
  third-party providers, readiness and mutable results remain native.
  Memoize condition intersection for exact immutable set identities and use
  direct lookup for a single desired value against a larger immutable set.
  All condition diagnostics and contextual updates remain native.
- SVO02-HF03: inspect generated XML reader methods one at a time. Exact
  BCL EnsureArrayIndex/ShrinkArray calls with immediate concrete array cast
  and element-type token can use typed array allocation. Refuse incompatible
  native helper shapes, foreign transpilers and unexpected call sequences.
  No new XML parser, object pooling, unsafe deserialization, or replacement
  of PBS/SpaceCore serializers. Runtime coverage may be zero on an unsupported
  generated reader shape.
- SVO03-HF03: queue already-generated assemblies identified from successful
  SpaceCoreX serializer registrations, drain new generations incrementally,
  report outstanding generations and discovery time budget backoff.
  JIT work remains title-only. Registrations occurring within the actual load
  can be prepared on subsequent title visits, not before their first creation.
- SVO04-HF01: qualify filter/terminal LINQ call pairs in native world
  reconstruction methods; fuse only exact same-element predicate overloads
  and preserve other Harmony prefixes/postfixes. Foreign transpilers and
  unknown method bodies are refused. There is no claim of world-graph reuse.
- SVO06-HF02: fence stale prewarm entries before native prewarm as well as
  restore, so a stale cached return cannot be relabeled as current. Record
  native restore attempts/hits, map disk existence and expected vs actual
  world-state hash mismatch observations. A mismatched state hash is not
  necessarily the sole cause (the native reader also validates signature,
  language and file format). No attempt to coerce a mismatched map snapshot;
  PBS's own fallback and next capture remain authoritative.
- SCO04-HF05: reduce repeated validation ownership queries, remove
  redundant full report captures mid-load, move initial event-handler
  discovery outside GameLaunched; retain SaveParsed crash checkpoint and
  ordinary final report with all stage timestamps and attribution.

Hosted source and managed qualification must pass before physical use.
Device-specific admission and speed improvement are still unverified; do
one ordinary gameplay run with existing caches/config, not a test matrix.
