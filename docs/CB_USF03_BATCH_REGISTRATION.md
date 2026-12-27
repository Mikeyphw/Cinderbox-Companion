# CB-USF03 — Whole-batch registration (no download orchestration)

USF02 pairing remains a separate, diagnostic-only default. A user must tap
**Start batch registration** in Settings → Nexus browser downloads to open a
fresh paired window permitting USF03 metadata receipt. No game storage,
provider credentials, NXM links, downloads, file writes to Mods, install,
replacement policy or queue execution are authorized by these routes.

## Wire contract

Same exact IPv4 loopback transport, Origin/Host restrictions, anonymous
GM requests, bearer and fresh nonce protection as USF02. New version
`cb-usf3`, four exact routes; all need authenticated headers and local
batch-registration opt-in. No body or cookies. Status and page sizes bounded.

* Batch: ordered list of 1–500 unique exact `modId:fileId` pairs with canonical
  positive decimal IDs (at most 12 digits each), game fixed to
  `stardewvalley`. Identity = lower-hex SHA-256 of ASCII
  `cb-usf3\nstardewvalley\n<modId:fileId>\n...\n`. Stable item ID =
  `<batch-id>:<zero-based index>`. Different order means different batch.
* `POST /usf3/begin`: X-CB-Batch (digest), X-CB-Total; creates staging record
  or acknowledges an identical count for the same digest.
* `POST /usf3/page`: X-CB-Batch, X-CB-Offset, X-CB-Items (1–20 comma-separated
  exact pairs). Only append at current offset or byte-identical retry of an
  already accepted page. Acknowledgement echoes exact identities / offset;
  gaps, overlapping extensions, duplicate pairs and conflicts are refused.
* `POST /usf3/commit`: X-CB-Batch; only complete digest-matching list becomes
  REGISTERED. Idempotent. Registered record remains immutable.
* `GET /usf3/status`: X-CB-Batch, X-CB-Offset; paginated receipt (up to 20).
  All acknowledgements carry protocol, game, batch identity, state, total,
  received count, offset and exact page pairs.

HTTP 400 invalid input, 401 auth/replay, 403 disabled/origin, 404 unknown
batch, 409 conflict/incomplete manifest, 429 capacity, 503 storage unavailable.
Up to 256 authenticated requests per window (64 pings); revoke remains possible.
Identity-only stages and receipts persist using bounded app-private files;
write + fd sync + atomic rename, no non-atomic fallback. Stage is not admitted
as REGISTERED until complete. Process-death recovery of acknowledged pages is
supported; full power-loss durability, durable worker recovery and queue
orchestration are outside USF03. 32 staged/registered records max; no implicit
eviction. Local queue/registry management will follow in USF06/07.

## Physical qualification

1. Install paired Cinderbox and NexusBatchDownloadX 2.6.0.2 builds. Disable
   the original script. Start batch registration and pair from Iceraven.
2. Choose a list of at least two Stardew Valley exact files. In download list
   More choose Register Cinderbox batch (no download), or use the equivalent
   Tampermonkey command. Confirm entire list, including entries outside the UI
   search filter. Match browser receipt and native latest batch prefix/count.
3. Register identical list again: same identity, count, one native record.
   Select >20 files to exercise pagination. Verify list remains unchanged,
   normal Download all is unchanged, Mods and native download queue untouched.
4. Interrupt midway, restart app and pair again, choose Resume batch
   registration. Verify exact same batch ID, no duplicate record.
5. Start diagnostics-only window: registration refuses. Revocation and
   expiration refuse authenticated requests. Mixed games and invalid inputs
   refuse locally. No automatic fallback to download on refusal.

## Qualification

Host JVM: compile UserscriptProbe.java and UserscriptBatchRegistry.java
with scripts/devtool/usf02/*.java. Run UserscriptProbeTest and
UserscriptBatchRegistryTest. Optional cross-repo qualification in fork:
`node tests/wire.js /path/to/compiled/classes` (binds test port 38473).
Only synthetic temporary private state; no real Nexus access.
