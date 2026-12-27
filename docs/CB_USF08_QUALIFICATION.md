# CB-USF08 — Integration, native lifecycle and userscript UI qualification

NexusBatchDownloadX v2.6.0.6 moves Cinderbox actions into its own existing
floating toolbar, download-list More menu and Settings. Only one optional
Tampermonkey menu opener remains. The panel contains connection controls,
registration/resume, default in-flight capacity, starting/stopping handoffs,
native status and paginated individual/batch actions. It does not install
mods; explicit Cinderbox review is still mandatory.

Security: all mutation buttons and settings edits in the Cinderbox panel
require trusted user events; confirmation is shown for consequential actions.
This mitigates ordinary synthetic clicks, not hostile page clickjacking.
The nine-digit code is entered in browser chrome, not a page password input.
Bearer credentials, claims and NXM links stay in private script scope;
the progress callback exposes only summary counts. No polling on open,
arbitrary browser routes, direct credential access or provider changes.
Validated status snapshots are frozen, bound to the exact registered batch
and one-use for controls; lost acknowledgement requires refresh. Native CAS
remains authoritative. Closing the panel does not stop admitted jobs or
the active scheduler. Pagehide stops the scheduler; a live unallocated
claim is released with exact claim/index and authentication if possible;
otherwise the bounded lease expires. Existing upstream cross-tab lock is
used and the scheduler stops if it loses ownership.

## Host/hosted qualification

- Run host Java transport/registry/coordinator/policy/management/outcome/
  lifecycle suites (CBUSF02 workflow). USF08 real socket lifecycle verifies
  native pause, stale claim/command denial, revoke, offline management,
  fresh pairing and token rotation, exact-once admission.
- Run generated-source hash/build check, syntax, JavaScript tests and both
  Java/JS real socket fixtures. Panel fixture tests cover trusted events,
  confirmation, no background calls, closure/reopen and entry-point hooks.
- Hosted fork job browser-ui runs actual generated script against a completely
  synthetic Nexus page at desktop 1024px and mobile 360px. It checks toolbar,
  Settings, code isolation, explicit registration and no synthetic mutation.
- Run Android full main/lab builds and relevant existing instrumentation,
  including Usf05MixedReplacementTest and Usf07OutcomeJournalTest. No
  code-bearing game references or provider credentials needed for host tests.

## Physical acceptance (operator, Iceraven)

Use a disposable/backup-tested mod setup; select two exact free Stardew
Valley Nexus files through the existing selection UI. Record mod:file IDs,
not the URLs, keys, code, or cookies. Use the actual Steam game inside
Cinderbox and its configured Mods directory (not the Android port). Confirm
filesystem access and existing nested organization before testing replacement.

1. Disable original Nexus Batch Download and standalone No Wait++ in
   Tampermonkey. Install the generated v2.6.0.6 only after host/build pass.
   On Iceraven find the toolbar Cinderbox button, Settings entry and list More
   entry. Test collapsed/expanded, narrow portrait and rotation. No localhost
   traffic just from opening the panel; no duplicate script UI.
2. Cinderbox Settings → NexusBatchDownloadX batch management → Start test.
   Open the script Cinderbox panel, Pair & test, enter app's nine-digit code
   in the browser prompt. Test connection, revoke, verify 401/refusal
   afterwards. Re-pair using a new window. Do not record the code.
3. Start registration-only window, select two exact files and register.
   Confirm ID/count matches native; repeated registration is idempotent, neither
   list nor history is mutated; no native download can start in this window.
4. Start a download window and re-pair. Register same ordered list; choose
   one in-flight job, start. Stop requesting links before allocation, restart,
   check no duplicate and same exact item (lease expiry fallback if killed).
   Refresh status; pause/resume handoffs, reorder/cancel unallocated rows,
   and test eligible native transfer controls. Native dispatch is not a
   completed transfer until journal reports it. Inspect native and browser
   status correspondence.
5. Review a new mod and an update to a nested existing mod with safe backed-up
   data. Exercise merge vs atomic clean, per-batch/per-archive overrides and
   new category. Existing nested location/config retained; no install before
   explicit confirmation. Confirm install and discard another archive;
   verify exact native and browser outcome counts. Clear native download
   history and reopen saved run; confirmed historical results remain.
6. Test app process death during pending registration/download/review and
   Iceraven page navigation, close/reopen panel, browser kill and re-pair.
   Verify safe recoverable jobs use fresh link; uncertain validation/install
   outcome refuses retry. No automatic installs or duplicate jobs.
7. Test expired pairing window, bad code, connection refused, stale controls,
   network failure and provider rate limit (do not induce excess traffic).
   Confirm UI reports actionable refusal without exposing credentials.
8. Record build IDs, userscript version, device/Android/Iceraven/Tampermonkey
   versions, batch ID prefix, anonymized exact IDs/statuses, screenshots with
   secrets masked, pass/fail and observations. Do not claim physical pass
   without actual device evidence.

Release remains blocked until hosted Android/browser tests and physical
acceptance pass. No publication from this WIP.
