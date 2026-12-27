# CB-USF06 — Bidirectional management and recovery

The registered ordered manifest is immutable. USF06 stores a separate
priority permutation, durable scheduler pause and per-row status in the
same atomically replaced run record. Existing USF04 run records are read
and migrated on the first durable change. USF05 policy lookup supports both
formats and continues to bind to the original exact manifest index/job/digest.

## Native controls

Settings → Tampermonkey batch management shows the active batch, all state
counts and paginated exact-file rows, native byte progress where known, and
controls. Open saved batch allows local inspection/control of existing runs
after revocation or process restart without opening a listener. During a
window the local UI and browser share one serialized coordinator; switching
saved runs is refused until the download window closes.

- Pause/resume handoffs: durable; pause invalidates the outstanding link claim.
  Already admitted jobs continue. Resume does not acquire credentials by itself.
- Cancel pending: cancels only unallocated READY/BLOCKED rows. It never
  deletes archive reviews or installed mods.
- Up/down: reorder unallocated READY rows by priority, without changing
  manifest identity/index or unrelated native queue positions.
- Individual pause/resume/cancel: dispatches the existing native foreground
  service controls for the exact matching eligible journal job. Acknowledges
  **request**, not completion; actual state and bytes come from the journal.
  Already-validating/installing jobs and staged reviews cannot be cancelled
  through these controls. Expired paused sessions become interrupted and
  require explicit retry with fresh authorization; resume restarts byte zero.
- Retry: explicit only for safe pre-allocation, failed, interrupted before
  validation, or cancelled states. Unknown/ambiguous/VERIFY_REQUIRED
  outcomes refuse replay. Retry creates a fresh claim/job, never reuses
  the previous NXM credential. Rate limits and native capacity still apply.

Native status continues to reconcile REVIEW to COMPLETE, and reads the
journal's terminal outcomes rather than treating a transfer receipt as an
installation. Native batch defaults and individual review policies remain
local and manual approval remains mandatory.

## Browser

NexusBatchDownloadX v2.6.0.4: after starting the registered batch, use
Tampermonkey → Cinderbox: Manage active batch. Choose the status page,
inspect exact IDs, progress and states, then enter a command when needed.
This menu can be used while link scheduling runs. A lost acknowledgement
or stale revision refuses the control rather than blindly replaying it.
Pause/cancel/reorder invalidates a pending claim; the browser discards any
returned link and waits for a new native claim. Following BLOCKED/DONE or
local stop, restart the same registered ordered selection to supply fresh
links, if required. A saved active manifest contains only exact identities.

## Transport

GET /usf6/status and POST /usf6/control use the existing authenticated
loopback download window, nonce/revocation enforcement and exact batch
identity. Status is paginated (20 items) and bounded, with aggregate counts,
original index, rank, state, attempts and non-secret byte counters. Controls
compare a durable revision before mutation. No job UUID, file path, bearer
link, API key or cookie appears in management responses. No browser route
enumerates other native batches or opens saved runs.

## Qualification

Host Java suite UserscriptBatchManagementTest covers migration, durability,
cross-batch refusal, revision CAS, claim invalidation, rank, native job
actions and journal state synchronization through a fake exact-job adapter,
retry, review/complete transition, offline reopen and USF05 membership.
Browser unit tests exercise exact identity/revision, invalid responses,
stale and unconfirmed action refusal. Java/JS socket fixture tests the
authenticated routes, pause/resume and review cancellation refusal.
Android runtime service controls, Iceraven/Tampermonkey and actual devices
still require hosted/physical qualification.
