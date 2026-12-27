# CB-USF04 — Native on-demand NXM orchestration (local WIP)

After USF03 registers an exact whole manifest, a distinct locally confirmed
**Start batch download window** permits a paired browser to orchestrate one
registered batch. Diagnostic and registration-only windows refuse these routes.
Isolated CBNX_LAB has no native download-window action. Main and device-lab
builds need the existing Nexus API key, storage and native service permissions.

The browser selects **Start registered Cinderbox downloads** on the same list,
confirms, and chooses 1–4 in-flight admissions. A native claim, not the list
iterator, decides which exact file needs fresh authorization. Actual archive
transfers remain serial in the existing native service; 1–4 is outstanding
native work, not parallel downloads. The existing resolver is used only per
claim, with at least 2.5 seconds between provider requests. Existing Nexus
restrictions still apply; no new provider access mechanism, cookies or API keys
are transferred. Only a valid fresh exact NXM link crosses the authenticated
loopback channel. No links are retained in persistent state or logs.

The native path reuses NxmUriPolicy, NxmAdmissionRuntime, its existing bounded
FIFO, exact identity recovery journal, ModDownloadManager and ModDownloadService.
A batch-specific requested job UUID is persisted before native admission and
correlates receipts. Batch jobs force explicit archive review independent of
the global auto-install preference. No batch replacement/install policy is
changed (USF05). Ordinary NXM and native service callers are unchanged.

## Protocol cb-usf4

Same authenticated, nonce-protected loopback as USF02/03. All USF04 calls need
explicit native download-window consent. One batch per window:
- POST /usf4/start: X-CB-Batch (registered manifest digest), X-CB-Slots (1–4).
- POST /usf4/next: X-CB-Batch. READY items claim only when native capacity and
  review backlog permit. CLAIM returns one exact index, pair and 120s claim.
  WAIT returns bounded wait, DONE means all items reached review/completion,
  BLOCKED means user inspection required; no further automatic admissions.
- POST /usf4/submit: X-CB-Batch, X-CB-Index, X-CB-Claim,
  X-CB-Link-A/B/C (700-character segments, total at most 2048). Validates
  claim and native exact-file NXM identity/expiry. Authorization is memory-only.
- POST /usf4/fail: batch/index/claim, X-CB-Reason RATE_LIMITED, RETRY,
  AUTH_REQUIRED or NO_NXM. Bounded three attempts; rate cooldown at least 30s;
  other retryable preallocation failures receive fresh links. Explicit
  auth/no-NXM failure or ambiguous/allocated native outcome blocks the run.
- GET /usf4/status: batch. Counts are native-observed, not browser speculation.

Writes use private atomic bounded run records with no authorization material.
Lost or ambiguous native outcomes are not blindly retried. A new window can
resume the same ordered list with a new pairing; accepted jobs are reconciled
against exact native job IDs. Full lifecycle recovery after journal eviction,
pause/cancel/reorder, per-item retry override and durable provider cooldown
across all batches are later USF06/07 work. A stopped/expired pairing prevents
new handoffs but does not cancel admitted native work. Review-reached count is
a historical receipt, not current installation status. A full 24-archive review
backlog applies backpressure; user reviews/discards archives in Downloads.

## Qualification

Synthetic host tests: USF02/03 suites and UserscriptDownloadCoordinatorTest
exercise staged identity binding, lease checks, exact claims, slots, retries,
rate-limit cooldown, restart reconciliation, duplicate refusal and absence of
credentials in durable state. Fork tests/download-wire.js talks to the real
Java listener with a fake admission adapter. Existing NXM source gates must
still pass. Full Android compilation and actual Iceraven + Nexus authorization
and native review remain unqualified until hosted and physical tests.

Physical: pair using download-window confirmation; register two Stardew Valley
files; start the registered batch. Verify the native Downloads exact file
receipts and review requirement. Re-run same registered list; no second jobs.
Test slot setting, review backlog refusal, expired link, native stop/revoke
and provider rate limit without logging private authorization links.
