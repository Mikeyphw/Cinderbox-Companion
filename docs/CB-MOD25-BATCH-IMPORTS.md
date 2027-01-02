# CB-MOD25 — Durable batch archive imports

Baseline: Companion master 8a021b2 (PR #141, CB-ROOT04). NexusBatchDownloadX export protocol audited at 585bbb3 (PR #5). No browser script change is required for its existing Cinderbox ZIP export.

## User flow
- Local Mods / Downloads: select one or multiple ZIP, 7z or RAR files directly from internal storage; folder import remains available.
- NexusBatchDownloadX: use Download ZIP for Cinderbox and select the downloaded parts in Companion, or use the browser's Share/Open with Companion action. SEND_MULTIPLE accepts both stream extras and ClipData.
- The same journal and native installation review queue handle all three routes. No extra grant prompt is introduced. Persistable permission is attempted silently; if unavailable the file is copied into private staging immediately. The original downloads are never removed.
- A process restart resumes the unfinished journal unless explicitly paused. A full review queue automatically resumes as capacity becomes available. An unreadable source can be selected again or skipped; completed reviews remain intact.
- A local archive is reviewed before applying. Replacement mode and category are saved with the exact queue receipt. Browser catalog metadata is descriptive only. Native reviewed Nexus installs retain their existing behavior.
- Exact mod payload fingerprints (relative paths, sizes and file bytes) suppress duplicate members and repeated sources in the active plan. Exact queued normalized ZIP hashes suppress duplicate queue admissions. Different variants of the same mod ID remain separate reviews; conflicting variants within the same ordinary archive are rejected. Existing installed mod identity and replacement validation still apply across separate import plans.
- A genuine multi-mod archive is an atomic install transaction per normalized review part. Review also checks required mod dependencies and minimum versions, including the projected effects on enabled dependent mods, and repeats the check before commit. SMAPI dependencies are ignored per existing policy. A dependency in a later review can be installed first using Move current review to end.
- Local install attempt evidence prevents blind replay after a process death. A freshly recovered, identical pre-install snapshot can be reviewed and retried; otherwise inspect installed Mods and discard or reconcile the retained receipt. The underlying provider-backed transaction and snapshots protect against partial replacement.

## Bounds and limitations
- 24 selected sources per plan, 24 pending review parts, 500 nested containers per normalization, depth 4, existing decompression budgets.
- Imports are queued together, not concurrent filesystem replacement operations. Per-review-part atomicity is not a global all-or-nothing transaction for all separately selected ZIPs.
- Copies are staged in private storage; temporary browser sources may need multiple copies until normalized. An expired *unstaged* source can require reselection if Android no longer allows reading it; no original or installed data is deleted to recover. If a document provider removes access to a folder, discard/reselect that folder if necessary.
- Archive validation and recovery tests are included but Android build/instrumentation and real Iceraven/Tampermonkey qualification are outstanding.

## Qualification
1. From Downloads select 3 standalone archives (one duplicate and one multi-mod), review and install them.
2. Export two browser ZIP parts from NexusBatchDownloadX, then share both from Iceraven. Confirm all manifests and descriptive metadata, including nested wrapper archives. Verify the original files remain.
3. Force-stop Companion during a source copy and after a review decision. Relaunch; verify completed items are not repeated and review mode/category survive. Repeat with a full review queue.
4. Put a dependent before its provider and verify dependency blocking, then move the dependent to the end and install the provider. Reopen dependent review.
5. Interrupt a replacement on a disposable mod library and verify provider transaction recovery with no partial replacement. Inspect any uncertain outcome rather than blindly retry.
6. Confirm picker operation with no additional permission prompt, browser sharing and folder imports on-device.
