# Alpha.11 — SCO10-HF02, SCO11-HF02, SVO02-HF02, SVO03-HF02

Continuation of PR #128 at alpha.10 head 48cfa54fc241ccc74b4bec9319ef196327699792.
Existing cache directories, cache schemas, and all mod settings are unchanged.

## SCO10-HF02

For native CP 2.9.1 build d26326d5, the recursive Include construction scope
now compiles the TokenString part factory. The exact two-Select/ToArray
constructor assignment is branched around only on a qualified scope. The
compiled delegate constructs fresh native TokenStringPart instances and
recursively invokes the native TokenString constructor for nested input.
The path appender constructs a fresh native LogPathBuilder from a single copy
of the segments. Native constructor initialization, diagnostics, migrations,
token-provider calls, condition parsing, validation, patch selection,
occurrence identity and concrete patch objects are preserved; no runtime
Include nodes or mutable patch objects are reused or flattened away.
Foreign or unmatched IL retains the original native pipeline.

## SCO11-HF02

Exact ModTokenContext.GetToken uses one resolved alias and short-circuit
parent/local/dynamic lookups, avoiding allocation of GetContexts' array and
enumerator. Within TokenManager/PatchManager synchronous updates, positive
token identity references can be reused only with enforceContext=false,
native parent type, exact name and unchanged structural mutation generation.
GenericTokenContext Save/Remove and AddAliasTokenName fence the memo before
and after mutation; nested update scopes restore the outer memo; missing
tokens and readiness-sensitive lookups are never cached. No token values,
conditions or state are memoized. If the exact UltraSmooth GetContexts
prefix would compete, registration arbitration cedes only that prefix
while this replacement is qualified.

## SVO02-HF02

PBS 2.0.14's private CreateFastXmlReaderSettings is positively identified
from its exact assembly and native IL. Its NameTable constructor can receive
a single-use BCL NameTable prepared during title ticks. PBS's original
common names and generated reader InitIDs literals seed the table, shifting
atom allocation and initial name lookup setup out of the native parse path.
The existing PBS settings, seed loop, serializer implementation, native
reader, character handling and save-object construction are unchanged.
No table is shared across readers or returned to the pool. Missing or
unready preparation, unknown shapes and foreign hooks use a fresh native
table. This is a native XML reader internal optimization, not a new XML
parser or a claim that the complete measured 10.233s has been eliminated.

## SVO03-HF02

The supplied SpaceCore 1.28.4/SpaceCoreX desktop assembly MVID
52bb332d-872c-4bb3-99c5-cdc6289f7d8c is qualified. Successful
RegisterSerializerType and first-seen InitializeSerializer results advance
a registration generation. No serializer is created by this mod. The
incremental scheduler prioritizes newly generated reader assemblies, bounds
its pending queue, and invalidates unconsumed preseeded name tables on
registration changes. Reader discovery and method preparation run only in
native title mode. Unknown SpaceCore builds retain ordinary discovery;
all actual serializer registration and mobile save-deserialization policy
remain native.

## Qualification

Managed fixtures cover actual compiler-shaped construction IL, fresh nested
parts and path identity, one-pass enumeration, per-context mutation fences,
bounded memo, IL string literal decoding, single-use table handoff and
XML event/value/atomization parity. Hosted Android SMAPI compilation and
archive verification are required before handoff. Device activation and
speedup must still be measured once on the installed physical build.
