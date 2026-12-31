# Cumulative alpha.13 — PR #128

Heavy alpha.11 run: 65 mods, 58 packs, 294 locations, 219.93 s load,
77.75 s world initialization, 159.17 s second-day CP update. Native PBS
captured 282 evaluated maps during the first load, so a restore miss is
not evidence that the map writer is broken.

Changes (existing on-disk cache keys/formats preserved):

- SCO10-HF04: directly consume exact branch tapes from the in-process
  or persisted recursive tree scope, including alternate observed branches,
  without re-inserting or looking up every descendant in the global LRU.
  Live branch fields still must match exactly. Native CP executes dynamic
  Includes, inheritance, validation, constructor payloads and effects;
  this is not a full replacement of the recursive PatchLoader. Bounded
  partial bundles retain useful observed branches rather than dropping whole
  oversize graphs; no historical replay reference chains.
- SCO11-HF04: mutual, exact alias-mutation ownership admission for the
  dependency and resolution adapters; real conflicting method/owner in
  refusal reports. The native ModTokenContext no-work fast path checks
  live HasNewTokens, exact immutable local providers and changed-token
  dependents. Unknown providers or ownership yield to native. Normalized conditions cache only exact invariant string operations or
  straight-line CP wrappers verified by IL, with an independent budget and
  per-method ownership checks. Arbitrary normalizers remain native. Nested qualified contexts reuse the
  outer exact-identity/epoch memo; independent updates do not share it.
- SVO06-HF03: for the pinned PBS build, file-byte proof acquired around a
  successful native map prewarm read permits reuse across an invalidation
  only when native restore would read identical disk content. PBS still
  validates world state, language and mod signature. All other stale
  speculative entries are fenced. Added capture-attempt timing. Existing
  state mismatch is not forced to restore.
- SVO07/SVO08: expand exact native LINQ query fusion to location loading,
  map reload, daily update and iterator bodies where present; qualify
  callsites and refuse foreign transpilers. No skipping map loads or
  delaying native world/DayStarted effects, and no complete incremental
  world reconstruction engine yet. The asset-request empty-index and
  dependency fast paths reduce unnecessary work without suppressing
  real invalidations.
- SCO04-HF06: bounded adaptive entry growth within hard byte budgets for
  branch, identity and constant-set caches, with eviction/growth evidence.
  CPU-only raw image candidate uses private cloned pixel arrays,
  per-patch identity/path, bounded LRU and conservative asset/day/title
  invalidation. Native texture ownership and all unsupported shapes stay
  untouched. Runtime signature admission required.
- SVO09: exact UltraSmooth DLL registration arbitration for context
  construction/traversal, no-work context, asset request and raw image
  hooks, in addition to previous condition and pending-index arbitration.
  Do not cede asset requests if the time-sliced manager isn't ceded;
  native image fallback avoids loss of UltraSmooth raw-cache lifecycle
  when its manager prefix is ceded. Record individual outcomes. Existing
  other UltraSmooth, PBS and SpaceCore hooks remain installed.

Local Python source checks and hosted managed fixtures are distinct
from device execution. Physical runtime performance and coverage remain
unverified. Keep all caches, use one ordinary heavy gameplay session
including a day transition after the hosted build passes.
