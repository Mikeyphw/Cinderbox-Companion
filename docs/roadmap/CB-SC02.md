# CB-SC02 — Live and crash log handling

The shared console now defaults to SMAPI-latest.txt. Use Console options → Live
log or Crash log to switch explicitly; neither falls back to the other. The
kind persists across launches. Automatic discovery is still restricted to
StardewValley/desktop/ErrorLogs, the established Cinderbox layout; explicit
SAF file and allowlisted folder selection remain available. Choosing a kind
while using an explicit folder keeps the folder; choosing a kind while using
a single document switches to automatic discovery. The log kind is visible
on the console and shared overlay. A source selection change archives the
previous session. Existing legacy Binder transaction numbers 16 and 17 remain
unchanged; kind-specific transactions 18 and 19 are additive and the Shizuku
service version is 12.

Upload confirmation binds the observed file identity, provider, granted
document URI (where applicable), kind and session. Reads preserve the same
provider and selected name, recheck the original file identity and observed
prefix/tail bytes at their original offsets, and require a stable complete
read of at most 8 MiB. Appends before the read are permitted; changes during
the read, rotation, truncation or witnessed rewrites fail closed. A rewrite
outside the retained prefix/tail cannot be detected retrospectively; full read
stability is checked by a second comparison. No background upload or alternate
provider fallback. Lab privileged access denial and the existing HTTPS
endpoint remain unchanged.

## Qualification

Host source checks and JVM witness tests cover kind, provider, URI, session
and identity binding; instrumentation uses private synthetic files to check
descriptor reads and wire bounds. On a physical device, verify both files
present, only-live/only-crash, rotation, missing file and grant revocation
with Direct/SAF/Shizuku/explicit Root as available. Confirm uploads only with
non-sensitive test logs and explicit consent. Real-device behavior and actual
SMAPI layouts outside the established default are not established by CI.
