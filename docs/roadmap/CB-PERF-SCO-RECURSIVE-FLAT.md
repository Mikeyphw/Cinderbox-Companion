# alpha.8 — recursive Include preparation compiler (SCO05-HF05)

Pinned CP 2.9.1 b2d750f944dff2c0a540a02dd2af653b09e378c4.
Native IncludePatch.AttemptLoad validates file existence, cycles, secondary
fields and readiness, then calls LoadPatches; PatchManager.Add initially
updates each actual patch and may recursively load children before indexing
the Include owner. The owner, IndexPath, LocalTokensIncludingInherited,
LogPath, readiness, PatchesJustLoaded, and unload semantics must survive.

## Flat construction tape
* Match the exact paired SplitPatches/ToArray and UniquelyNamePatches calls
  in the native LoadPatches IL. Cold path runs the native split iterator
  once, capturing output source ordinals, original-vs-clone identity,
  Target/FromFile and split log name, then the native naming output.
* Replay an ordered linear list of instructions: original input row or
  native PatchConfig copy constructor, assign the exact split fields and
  final name. Always create fresh clones from the current input (including
  current mutable payload, When, local tokens and any native copy behavior);
  never serialize or retain a CP PatchConfig, IPatch, or IManagedTokenString.
  The native whole-list migration and full LoadPatch processing still run.
* Exact live ordered Action/Target/FromFile/LogName signature is the key.
  These are all fields the pinned split/naming logic consults. Names,
  cartesian split order, case, duplicate children, null/empty inputs and
  copy constructor quirks stay native. Aliased input model references,
  unknown shapes, foreign hooks, bad/oversized tapes go native.
* Each actually activated recursive subtree records a flat native-observed
  preparation bundle in first-occurrence order. On subsequent sessions
  the parent's exact key can warm all observed descendant plans with one
  persistent read. Every branch independently matches actual live input:
  dynamic FromFile, conditions, changed content and inherited local token
  values cannot cause speculative loads or stale branch selection.
* Persistent cache is new sco-flat-include-v1; existing CP/SCO caches
  untouched. Checksummed, identity-bound CpTokenCache; 32 MiB/2048 disk,
  16 MiB/256 hot, subtree max 2 MiB/256 distinct plans; bounded asynchronous
  publication 32 items/16 MiB. No synchronous publication, no scan per write.
  Old entries remain compatible.

## Literal leaf construction
For the exact AggregateMigration whose readonly Migrations array is empty,
native TryParseString on plain token-free non-special text has no migrations,
token validations or preValidate invocations. Construct a fresh native
LiteralString directly with the current breadcrumb; whitespace-only/null
matches native empty. Retain the qualified native lexer/migration/constructor
ownership gates and native fallback for legacy migrations, tokenized,
malformed or unknown expressions. No live value or path cached.

## Boundaries
This flattens the **preparation tape** and compiles literal leaf construction,
not the native runtime Include ownership hierarchy. Full removal of native
Include nodes or reuse of detached patch objects would change unload,
diagnostic, registration and local-context behavior and is not admitted.
Actual native patch instances are always fresh; all runtime token evaluation,
author validations and branch activation remain native.

Verification: managed native-shaped fixture split/naming, ordered clone
isolation, changed/aliased inputs, persistent validation, paired IL matcher;
physical activation and performance pending. Keep the existing DSV test
profile/cache/config; only replace manifest and DLL; one ordinary session.
Observe flatIncludes.cache.savedSplits/savedNames/rows/treeHits/treePlans,
literalPlanHits, native Include self/inclusive, context and wall times.
