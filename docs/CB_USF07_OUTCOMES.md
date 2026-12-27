# CB-USF07 — Unified dashboard, outcome evidence and recovery

Open Downloads → Open batch dashboard or Settings → Tampermonkey batch
management. Both surfaces use the same serialized coordinator and saved-run
selector. The dashboard displays aggregate confirmed installation, discarded,
unverified completion and pending review counts, current state, exact file ID,
reason, progress and eligible retry per row. The review shortcut opens the
**next global archive**, not an arbitrary batch row. User review and approval
remain mandatory. The operation-history shortcut supports manual reconciliation.

## Outcome identity and durability

An installed outcome means the native journal recorded INSTALLED for the
same job UUID, Nexus exact-file pair and registered batch index. It is a
historical native operation result, not proof that the same file remains
installed after later updates/removal. COMPLETED is legacy/unqualified; it is
never counted as confirmed installation. DISCARD is distinct from transfer
cancellation. The browser cannot supply installation evidence.

The ordinary journal is bounded. Before removing previously committed
terminal Nexus rows during eviction or Clear history, it records any exact
registered-batch row to the private outcome store. Newly terminal rows are
prioritized until their journal transition has committed. One atomic record
per batch/index binds job and pair, status and journal timestamp; conflicting
or corrupted evidence refuses removal rather than fabricating a result.
A previous attempt cannot certify a new job. Live exact journal evidence
takes priority; if absent, the matching private retained record may be used.
Previously observed confirmed installations and discards persist in the run.
Unknown/mismatched receipts never promote to installation or permit replay.
The store is bounded by the registered batch limits; no provider credentials,
paths, mod contents or user-defined diagnostic strings are stored.

Run format cb-usf7 preserves manifest index, job UUID, scheduler state,
priority and revision, and persists an allowlisted reason. USF04 and USF06
runs migrate upon durable change; USF05 membership validates all formats.
Legacy COMPLETE without an exact INSTALLED observation remains unverified.
Previously lost historical journal rows cannot be reconstructed.

## Recovery

Reasons distinguish native transfer/validation/install phases, rate limits,
fresh authorization required, admission refusal/duplicate, missing or
mismatched receipts, interrupted pre-validation jobs, actual review,
discarded and confirmed installations. Retry is offered for safe candidate
states and revalidated at dispatch; a new claim/job and fresh Nexus link
are required. Uncertain, missing, corrupt or VERIFY_REQUIRED outcomes
require inspection, not a blind retry. Handoff controls retain USF06
semantics; installation is never automatic.

NexusBatchDownloadX v2.6.0.5 validates diagnostic fields, outcome counts,
row identities and retry eligibility in the existing authenticated
management routes. It displays the same counts and reason codes. No new
browser route, credentials, or authority over installation is introduced.

## Qualification

Host UserscriptOutcomeRecoveryTest covers v6 migration, exact retained
installation/discard, isolation and stale attempt rejection, corrupt and
conflicting records, unknown outcome refusal, restart recovery and USF05
membership compatibility. Usf07OutcomeJournalTest covers real Android
journal clearing and exact retained terminal outcomes in an isolated
test context. Android compilation, instrumentation, native filesystem
and provider/physical Iceraven qualification remain required.
