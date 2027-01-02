# CB-MOD28 — Large-library performance

## Scope

- One in-memory catalog per current storage scope and immutable installed inventory.
  Normalized search documents and the most recent full stable sort are reused across
  searches, filters, grouping and expansion. Sort metadata is keyed by the chosen
  comparator and its relevant update, compatibility or install-date inputs.
- Keep lazy row keys, whole-group counts, filter semantics, selection guards and
  per-scope scroll position. Locate a saved scroll anchor on a worker instead of
  allocating a key map of all visible rows on the UI thread.
- Check cancellation during metadata and hierarchy preparation. Superseded
  projections remain guarded by the existing generation check.
- Resolve a valid complete profile with a single required closure and topological
  ordering, plus one optional-dependency audit when needed. Fall back to the
  existing per-root diagnostics for invalid targets. Reuse the revision-bound
  graph and resolved logical IDs in the deployment review.
- Nothing changes the physical folder transaction, recovery, provider binding,
  manifest fingerprint or game-stopped guards. No persistent cache format change.

## Qualification

Managed tests exercise 3,000-row catalogs, repeated queries, changed storage and
inventory, filter/sort parity, 3,000-addon profile targets, no-op deployments
and invalid targets. The existing CBUX08 instrumentation measures the actual
warm cache and graph reuse paths. Physical-device verification is still required:
scroll and expand rows, search and clear, remount or update a mod, check ordering,
then activate and return from a large profile with the game stopped. Compare
frame timing, projection timing and physical deployment separately; CPU savings
do not imply faster provider filesystem writes.
