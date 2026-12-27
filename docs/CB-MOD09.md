# CB-MOD09 — Manifest dependency planning and exact-file queue

## Workflow

- Advanced mods → Health → Dependencies (all enabled installed roots), Downloads →
  Dependency queue, or **Review dependencies** on a valid archive review (incoming
  manifests plus local providers).
- Required and optional dependencies, including ContentPackFor, are recursively
  traversed from observed manifests. Optional requirements are shown but not
  traversed or selectable unless enabled. Known providers precede dependents;
  minimum version constraints are accumulated per case-folded UniqueID. Selected providers must have their known unresolved required prerequisites selected earlier or already satisfied. Duplicate
  identities, disabled providers, old/unknown versions, required cycles, and
  ambiguous prerelease comparisons are reported; incomplete or cyclic graph
  observations cannot schedule a new queue.
- For a missing/old/unknown-version provider, select Find exact Nexus file. Enter
  the documented mod name or Nexus mod ID, or use an installed manifest's
  Nexus update-key hint. Select a candidate listing and a specific file; a search
  result or a Nexus file version is NOT proof of SMAPI identity.
- Save reviewed queue (up to 32 exact files). Fresh complete inventory and
  unchanged archive digest/manifests are rechecked, then known dependency order
  is persisted. Only selected providers are queued; unknown remote topology
  cannot be guessed. Open next Nexus file opens the canonical existing browser
  handoff (Iceraven preferred). Complete Nexus authorization and native review.
  Fresh complete inventory must prove one enabled matching UniqueID satisfying
  all minimums and known required transitive prerequisites before the queue advances. Existing downloads/reviews are not
  duplicated. Rescan after installations to discover new transitive dependencies.
- A staged origin remains the native FIFO review head. This planner does not
  reorder, remove, or approve staged archives. If dependencies must be installed
  first, discard the origin archive explicitly and re-download it afterward.
  No automatic downloads or installations start from merely opening a plan.

## Exact-file safety

- Private, durable guard binds Nexus mod:file → expected UniqueID and minimums,
  not a browser URL or credential. Existing active/protected journal identities
  cannot be newly bound or strengthened during a transfer or review; admission
  and binding publication share the journal lock.
- The native service forces review for exactly bound files regardless of global
  auto-install preference. Batch provenance remains separate. Preview must
  contain exactly one matching manifest meeting every accumulated minimum;
  explicit install rechecks the current binding. Archive digest, replacement,
  destination fingerprint, and transaction safeguards remain unchanged.
- Missing/wrong archive identity or an ambiguous version disables installation;
  discard remains bound to the exact review receipt. Clearing the operator
  queue does not cancel downloads or remove guards for already handed-off files.
  An existing binding cannot be repurposed for another UniqueID. Guards are
  bounded to 512 durable identities; there is no automatic unsafe eviction.
- Remote file discovery is only against the existing Nexus source on explicit
  user action. No undocumented UID-to-Nexus API, automatic authorization,
  Nexus bearer URLs, or downloads in the isolated lab. Game/SMAPI compatibility
  is not established by resolving dependency manifests.
- Limits: observed graph up to 4,000 constraint nodes, 16,000 examined edges,
  128 traversal depth; partial observations are not treated as complete.
  Displayed candidate results use the existing first page and at most 200 files.

## Qualification

JVM graph/identity tests: recursive order, merged version constraints, optional
branches, case-folded cycles, duplicate provider ambiguity, staged providers,
content packs, unknown versions and incomplete inventory, incorrect exact-file
manifest rejection. Android store/preview exercise: durable binding, clear
retains guard, wrong archive version rejection and protected journal exclusion.
Local source guards check that the service forces exact review and VM revalidates
before install. Hosted Android and physical Iceraven/Nexus testing remain
required. No claim of authenticated provider manifest discovery or physical
automatic queue qualification.
