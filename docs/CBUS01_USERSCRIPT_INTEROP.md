# CB-US01 — Standard NXM userscript interop (staged)

Baseline: `20817a595fa2d58755790213759215368eeda75e` (PR #89 merged).
Reference: Nexus Batch Download (Listing Pages) v2.6.0, GPL-3.0-or-later, SHA-256 `18fba915f7083334daa961a2cc923345a2806ffbdf4e675bb037572eb4fbe706` (user-supplied bytes; not vendored or modified). Bundled Nexus No Wait++ v2.2.10 retains its upstream attribution. No new script or browser extension is shipped.

## Compatibility findings

- Batch mod-manager mode resolves the exact selected file, requests an NXM link, and calls `location.assign(url)` (`resolveDownloadUrl`, `sendToManager`, `openExternal`). This is compatible in principle with Android's standard NXM VIEW intent; no Cinderbox pairing metadata is required by that intent.
- The userscript records `started` and may remove the item when navigation is requested, not when Cinderbox acknowledges admission. Its default inter-file gap is 2500 ms; browser external-protocol/user activation and app foregrounding can interrupt the sequence. A slow gap is not a delivery guarantee.
- Native URL resolution still requires the user's Nexus API key. Cinderbox only accepts Stardew Valley NXM links with bounded IDs and a nonexpired key. Existing native archive review, validation, installation and rollback remain authoritative.
- Standard `file_id` and `nmm=1` are now included in native exact-file browser URLs. Legacy bridge parameters stay for compatibility. The userscript auto-start logic skips certain `tab=files` pages, so explicit Mod manager download may be necessary. No automatic download is promised.
- NXM authorization is encoded as query parameters rather than interpolated into an API URL. Non-VIEW intents cannot initiate the NXM download path. The existing isolated LAB restriction remains.
- Folder and zip saving use browser capabilities that may be unavailable in Android Firefox; these modes are not the native integration path.

## Trial on Android

1. Install the upstream script in a compatible userscript manager; disable the old custom extension and any separate No Wait++ script during the trial, to avoid double interception.
2. Configure the Nexus API key in Cinderbox; sign into Nexus separately in Firefox. Do not copy Nexus cookies or keys into the userscript.
3. Select one Stardew Valley file. Choose the userscript's Mod manager mode, confirm external app opening if Firefox asks, and inspect Cinderbox Downloads for the exact file.
4. Keep the script's RemoveAfterDownload setting off during trials. Verify each native admission before proceeding. Use a harmless test mod and keep installation approval enabled during qualification.
5. Repeat for a second distinct file, then for the same file; inspect native receipts and failures. Test a refused external handoff, expired NXM link, process restart and wrong-game link. Never record raw authorization URLs in evidence.

## Remaining work

CB-US02 replaces the single-flight drop with a 32-request process-local FIFO, including the active resolver. Exact mod/file duplicates in the FIFO are refused; the existing atomic journal independently refuses protected duplicate downloads. Expiry is checked again before resolution. The Downloads screen exposes waiting, resolving and the last 32 redacted results. CB-US03 now persists exact mod/file identity and a locally generated UUID before acknowledging a browser request, and persists dispatch intent before starting the native job with that UUID. Recovery marks unstarted requests as requiring fresh authorization; uncertain dispatch is verify-only unless a native journal row has the same UUID, Nexus source, mod ID and file ID. A native record is not proof of archive verification or installation. Only identity/phase data are written; authorizations do not survive process death. Downloads exposes explicit exact-file fresh-link actions and dismissible tracking (not job cancellation). A full or unreadable tracking ledger refuses new requests. Do not claim browser delivery reliability yet. CB-US04 tests physical Firefox/userscript-manager behavior. CB-US05 retires legacy extension/pairing only after qualification; CB-US06 runs full acceptance. Existing legacy and LAB CI stay intact for now.

No live Firefox, Nexus, Android device, or release qualification is implied by source checks.
