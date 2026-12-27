# CB-USF09 — remembered direct connection

Enable direct connection from native Settings once, then authorize the
NexusBatchDownloadX toolbar panel with the displayed one-time code.
Subsequent actions reconnect automatically, including after token expiry
or app restart. Opening Cinderbox restores the loopback listener while the
app process is alive. There is no separate keep-alive service.

The app stores only a derived SHA-256 verifier in no-backup private storage;
the userscript saves its grant only in GM storage. Reconnection uses a
single-use 30-second challenge and HMAC-SHA256 proof, not a raw grant. Session
tokens remain bounded and rotate; nonce replay protection and exact native
admission remain in force. Only an explicit 401 authentication refusal may
retry, never an ambiguous transport error. Native Stop / revoke deletes
the verifier; browser Revoke does the same through authenticated transport.
Local forget alone does not revoke native trust. Temporary sessions remain
available for unremembered diagnostics. No actual installation bypass.

Physical acceptance: enroll once, register an exact list, close/reopen the
script panel, kill/reopen Cinderbox, refresh without a code, expire session
and refresh, revoke, confirm refusal, enroll again. Review every archive
through native Downloads. No Nexus credentials or grant should appear in
page DOM or logs.
