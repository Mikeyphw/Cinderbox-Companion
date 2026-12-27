# CB-USF02 — Tampermonkey transport probe

The temporary probe is independent of legacy extension pairing, standard NXM
intake, and the Mods subsystem. It is exposed in Settings → Nexus browser
downloads, including the isolated flavor. There is no automatic start,
background service, install/download endpoint, persistent app secret, or
game/storage access. The isolated and device flavors may not use the probe
simultaneously because they share the experimental port.

## Physical acceptance (Android 16 / Iceraven / Tampermonkey)

1. Install a build containing this change. The main app or Cinderbox Device Lab
   may be used; the latter requires CB-NX device-lab support (PR #93).
2. Install NexusBatchDownloadX 2.6.0.1 in Tampermonkey. Disable the original
   Nexus Batch Download script and standalone No Wait++ to avoid duplicates.
3. In Cinderbox Settings → Nexus browser downloads, start Tampermonkey
   connection test. Keep Cinderbox in Recents. Note the nine-digit code.
4. Open a normal HTTPS Nexus page in Iceraven. In the Tampermonkey menu select
   Cinderbox: Pair & test. Allow access only to 127.0.0.1 when prompted.
   Enter the app code promptly. No Nexus login/API key is required for the probe.
5. Confirm browser authenticated reply #1 and native authenticated replies: 1.
   Run Test connection, confirm reply #2 and native count 2.
6. Reload Nexus or open a second Nexus tab; run Test connection again; verify
   the counter advances. Run Revoke connection; the native window should stop.
7. Test connection should now refuse. Restart the native window and repeat
   with an incorrect code; five incorrect attempts lock the code. Stop the
   window and ensure reconnect requires a fresh code. Check process death and
   10-minute expiry with a separate fresh session.
8. Record device OS, browser and Tampermonkey versions, app build identity,
   steps/results, and redacted screenshots. Do not disclose code, token,
   credentials, or mod paths. Test standard NXM separately if desired.

Expected: browser and app reply counts agree; no mods are touched. An
unavailable localhost connection, mixed-content/permission refusal, timeout,
or effective Origin from a web page is a failed physical gate, not an excuse
to broaden the listener or enable insecure CORS. The probe intentionally uses
IPv4 127.0.0.1, port 38473, anonymous GM requests with redirect refusal.
An up-to-date Tampermonkey build supporting redirect:error is required.
Physical verification of that capability remains pending.

## Protocol

HTTP/1.1; exact Host 127.0.0.1:38473, no cookies, no request bodies, no
transfer encoding, absent Origin or Firefox extension UUID origin, no CORS.
GET /usf2/hello returns protocol cb-usf2 and a random single-use challenge
(valid 30 seconds). POST /usf2/pair supplies X-CB-Code and X-CB-Challenge;
the local operator code expires after two minutes, with five failed attempts.
Success returns a 256-bit bearer token and remaining window milliseconds.
GET /usf2/ping and POST /usf2/revoke require bearer + fresh X-CB-Nonce (32
URL-safe characters). Ping echoes nonce and increments the native count.
Revoke closes the session and listener. Native Stop does likewise, as does
expiry/process death. At most 64 ping nonces; no protected state is exposed.
The socket probe authenticates possession of the one-time code/token, not
a specific browser installation or a trusted Nexus login. It does not guard
against a compromised device or malicious local process occupying the port.
USF03 batch admission is explicitly not implemented by USF02.
