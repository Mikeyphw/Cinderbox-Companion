# SCO05-HF03, SCO06-HF02, SCO07–SCO08 — alpha.6

Alpha.5 physical evidence: 54.20 s SaveAddedLocations to Ready (different
active inventory), 603 analysis disk hits, 22 template publications, 8,623
dependency hits, zero index-copy activations despite installed IL. DSV's
largest recursive Include subtree still took 19.40 s inclusive. Native
CP2.9.1 source b2d750f944dff2c0a540a02dd2af653b09e378c4 reviewed:
PatchLoader.LoadPatches/SplitPatches/TryParseCondition, IncludePatch,
TokenString, LexTokenToken, Lexer, InternalExtensions.SplitValuesUnique,
Token.ApplyContains, ImmutableValueProvider and ModTokenContext.

## SCO05-HF03: recursive Include construction
* Fix alpha.5 index helper for the actual Roslyn singleton collection
  expression passed as IEnumerable<int>, including read-only lists. Fresh
  parent+child arrays; nonmatching shape falls back to native Concat/ToArray.
  Separate fast/fallback counters.
* Fuse both exact SplitPatches MoveNext IL call sequences (native split,
  ordinal-ignore-case distinct, ToArray). No-comma and token-free comma
  paths use the audited native literal semantics; complex paths run native
  lexical parsing once then cache the ordered distinct string template.
  Always return private copies of nonempty arrays; no deduplication of
  patch instances or source files. Unknown flags, size and ownership fall back.
  Avoid stacking CP10 split-cache admission when the fused lane owns the read.
* Use compiled qualified getters for secondary-file validation, preserving
  original property order and live values. Unknown enumerable semantics stay native.
* In the same qualified Include scope, replace native placeholder traversal's
  repeated LINQ/stack allocations with an ordered fresh traversal. Preserve
  native reverse recursive DFS and read child arrays only after yielding their
  parent; literal and single-token cases avoid stack allocation. No sharing
  migrated or otherwise mutable lexer objects between patches.
* Render no-input lexical token text directly, identical to native GetRawText;
  token arguments and migrations still pass through native CP.

## SCO06-HF02
Use allocation-free ordered structural name keys (up to eight names), bounded
per weak context identity with LRU eviction. Still forbid stale publication
during nested mutations. Only dynamic registration and alias registration
modify the tables ResolveTokensUsed reads; native local registration/removal
remain ownership guards but no longer clear the immutable union. Instrument
native misses, guard cost, lookup cost, eviction, and stale publication.

## SCO07
Reuse the **native** immutable set from SplitValuesUnique for repeated exact
ready, token-free literal values with no normalization delegate. No evaluation
of config-dependent, mutable, invalid, unready, external, random, or otherwise
tokenized values. Preserve condition construction, diagnostics, source
order, migrations, and native token lookup; no speculative branch elimination.

## SCO08
Specialize native ApplyContains for the actual exact immutable HasMod provider,
only when the live sequence is that provider's installed-mod set, the input is
CP's own parsed input argument and no normalization is active. Use the native
set comparer, OR semantics and native true/false singleton sets. After any
other reserved-argument transformation, or unknown provider/syntax/context,
fall back. This does not delete HasMod conditions, bypass required-mod
authorization, fold mutable config values, or replace foreign condition
evaluation hooks. Configuration specialization and deeper semantic branch
elimination remain separate future scope.

All new construction lanes are guarded by the exact qualified runtime,
method/IL shape, ownership and Include construction scope. Existing CP/SCO
cache keys and formats remain unchanged. No library-wide source scans, no
content rewrites and no persistent mutable native models. Managed fixtures
qualify pure operations and compiler-emitted call shape; Android hook activation
and economics must be measured via one ordinary subsequent play session.

Retain config and existing cache; replace DLL and manifest only. Inspect
constructionReason, patchIndexCopies/Fallbacks, pathReason/pathTemplates,
expressionReason, compiledValidation, staticExpressions, dependency counters
and CP09 Include self/inclusive timings. Include DSV, Ridgeside and East Scarp
in the normal test if they are part of the desired profile. Do not require
a four-arm benchmark.
