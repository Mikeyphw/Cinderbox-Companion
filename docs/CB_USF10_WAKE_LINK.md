# CB-USF10 — Launch Cinderbox from NexusBatchDownloadX

The existing remembered authorization remains required once. In the
userscript toolbar, select **Download with Cinderbox**, confirm the selected
exact files, and the script registers the list and begins the native
handoffs after authentication. Registration-only and previously registered
batch actions remain available.

The fixed Android VIEW link is
`cinderbox-companion://userscript/connect`. It is never a download request.
The main activity consumes the scheme before NXM or file imports, accepts
only the exact URI and action, ignores download-navigation extras for wake
links, and resumes only an already enrolled browser bridge. The private lab
does not register external VIEW filters and rejects explicit VIEW intents.
No new service, permission, or boot receiver is required.

On explicit opening of the toolbar panel, a remembered session may be
checked without mutation. A recently authenticated connection is tested
directly; otherwise a cold/unknown connection launches the app in the
trusted action before asynchronous work (Android browser external protocol
dispatch may require user activation). A bounded read-only startup poll
waits for authentication; no batch command is retried after an ambiguous
transport failure. If Iceraven blocks the external launch, the explicit
Open Cinderbox button is the fallback. Android may bring Cinderbox to the
foreground or suspend Iceraven; return to Iceraven to resume if necessary.
Every archive still requires native review.

## Physical acceptance (Iceraven/Tampermonkey)
- Install matching Cinderbox build and userscript 2.6.0.8. Enroll once.
- Force-stop Cinderbox (do not revoke trust). Keep the Nexus list open.
- Open the toolbar Cinderbox panel, choose Download with Cinderbox and confirm.
- Accept Android/browser external-app prompt if displayed. Verify the app
  opens from a stopped process; return to Iceraven if backgrounded.
- Verify registration and native handoffs resume without a new code.
- Repeat with Cinderbox running: a verified live connection should stay in
  the browser. Test refused trust, missing handler, and stop while waiting.
- Check Downloads for exact selected files, no duplicate jobs, and mandatory
  archive review. Confirm ordinary NXM manager links still launch and work.
- Verify malformed wake links, including query, fragment, wrong host, and
  path, do not trigger admission/import. Revoke trust and check that waking
  the app does not recreate it.

Host tests do not prove Iceraven's Android external-protocol behavior.
