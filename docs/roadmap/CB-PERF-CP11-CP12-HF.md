# CP11-HF01/HF02 + CP12-HF01 — 0.12.1

Test C confirmed successful device activation but a 59% longer Ready checkpoint
than B2, with differing memory pressure and asset activity. CP11 stored 29,464
lexical plans and evicted 27,416. CP12 admitted 58 tapes, served 265 RAM hits,
evicted none, and spent 432 ms on qualification. These are single-run observations,
not proof that the changes caused the overall regression.

## CP11-HF01

Successful complex lexical results must occur twice before capture. A bounded
8,192-key / 4 MiB estimated history protects the resident cache against one-shot
scans; refused plans are suppressed while present in history. The resident
budget starts at 512 entries / 2 MiB and grows under repeated-key pressure to
4,096 entries / 8 MiB, then uses LRU. History and plans clear at stop. These
limits are estimates, not RSS. Simple shortcuts remain uncached.

## CP11-HF02

Compile the exact constructor/getter delegates once during install, plus closed
strongly typed array and linked-list builders. The simple path directly builds
fresh token/list nodes without a descriptor array, reflection, or a cache lock.
Complex plans remain immutable and each replay creates new mutable CP nodes.
The pinned CP lexer is probed with actual original results before activation;
missing dynamic-code support, delegate failure or probe mismatch refuses only
CP11, leaving CP10 available. Host tests exercise interface-typed Harmony return
replacement, nested/empty input, mutation, and exceptions. No Android JIT
performance claim is made until the device run confirms activation.

## CP12-HF01

Admission uses observations and verified disk read cost: second encounter for
mean disk cost >=1 ms; third for >=0.1 ms; fifth for cheaper reads. At 300 ms
of measured tape creation and parity work, stop starting qualification for the
session. This is a soft budget (one in-flight candidate may exceed it), not a
hard time limit. A bounded history reserves a key once and suppresses repeated
qualification after eviction/failure while history retains it. Exact model
parity is still mandatory: compare the serialized candidate against the
ordinal baseline as it is written, avoiding the second full output string.
No hash-only, shape-only or token-only admission. Existing disk/authoritative
fallback, checksum, key, negative cache and original parse behavior unchanged.

## Test D

Use the same save, mods and native settings as C, preserve the warm cache, and
keep `ContentPatcherMode=Replay`, `ContentPatcherHotCache=true`,
`ContentPatcherIncludeOptimization=true`, `ContentPatcherIncludeStructure=true`,
`ContentPatcherAdaptiveReplay=true`, `DetailedProfilingEnabled=true`. Reboot if
possible to reduce background pressure; no console required. Send the CP09
JSON after day start and SMAPI log. Compare structure history, stores, evictions,
compiledDelegates, replay/capture/original times and tape attempts, budget/cheap
deferrals, parity, RAM hits and read costs. If needed isolate CP11 and CP12 on
this same version with a matched control. Keep opt-in defaults unchanged.
