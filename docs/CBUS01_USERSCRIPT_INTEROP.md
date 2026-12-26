# CB-US01 — Standard NXM userscript interop (staged)

Baseline: `20817a595fa2d58755790213759215368eeda75e` (PR #89 merged).
Reference: Nexus Batch Download (Listing Pages) v2.6.0, GPL-3.0-or-later, SHA-256 `18fba915f7083334daa961a2cc923345a2806ffbdf4e675bb037572eb4fbe706` (user-supplied bytes; not vendored or modified). Bundled Nexus No Wait++ v2.2.10 retains its upstream attribution. No new script or browser extension is shipped.

## Compatibility findings

- Batch mod-manager mode resolves the exact selected file, requests an NXM link, and calls `location.assign(url)` (`resolveDownloadUrl`, `sendToManager`, `openExternal`). This is compatible in principle with Android's standard NXM VIEW intent; no Cinderbox pairing metadata is required by that intent.
- The userscript records `started` and may remove the item when navigation is requested, not when Cinderbox acknowledges admission. Its default inter-file gap is 2500 ms; browser external-protocol/user activation and app foregrounding can interrupt the sequence. A slow gap is not a delivery guarantee.
- Native URL resolution still requires the user's Nexus API key. Cinderbox only accepts Stardew Valley NXM links with bounded IDs and a nonexpired key. Existing native archive review, validation, installation and rollback remain authoritative.
- Standard `file_id` and `nmm=1` are included in native exact-file browser URLs. US05 removes all Cinderbox-specific query parameters from the production route. The userscript auto-start logic skips certain `tab=files` pages, so explicit Mod manager download may be necessary. No automatic download is promised.
- NXM authorization is encoded as query parameters rather than interpolated into an API URL. Non-VIEW intents cannot initiate the NXM download path. The existing isolated LAB restriction remains.
- Folder and zip saving use browser capabilities that may be unavailable in Android Firefox; these modes are not the native integration path.

## Trial on Android

1. Install the upstream script in a compatible userscript manager; disable the old custom extension and any separate No Wait++ script during the trial, to avoid double interception.
2. Configure the Nexus API key in Cinderbox; sign into Nexus separately in Firefox. Do not copy Nexus cookies or keys into the userscript.
3. Select one Stardew Valley file. Choose the userscript's Mod manager mode, confirm external app opening if Firefox asks, and inspect Cinderbox Downloads for the exact file.
4. Keep the script's RemoveAfterDownload setting off during trials. Verify each native admission before proceeding. Use a harmless test mod and keep installation approval enabled during qualification.
5. Repeat for a second distinct file, then for the same file; inspect native receipts and failures. Test a refused external handoff, expired NXM link, process restart and wrong-game link. Never record raw authorization URLs in evidence.

## Remaining work

CB-US02 replaces the single-flight drop with a 32-request process-local FIFO, including the active resolver. Exact mod/file duplicates in the FIFO are refused; the existing atomic journal independently refuses protected duplicate downloads. Expiry is checked again before resolution. The Downloads screen exposes waiting, resolving and the last 32 redacted results. CB-US03 now persists exact mod/file identity and a locally generated UUID before acknowledging a browser request, and persists dispatch intent before starting the native job with that UUID. Recovery marks unstarted requests as requiring fresh authorization; uncertain dispatch is verify-only unless a native journal row has the same UUID, Nexus source, mod ID and file ID. A native record is not proof of archive verification or installation. Only identity/phase data are written; authorizations do not survive process death. Downloads exposes explicit exact-file fresh-link actions and dismissible tracking (not job cancellation). A full or unreadable tracking ledger refuses new requests. Do not claim browser delivery reliability yet. CB-US04 adds synthetic Android intent-to-ledger checks and the read-only physical verifier below. CB-US05 removes the legacy extension dependency from the default production flow: no loopback listener can start by default, and the legacy Settings panel and Downloads polling are disabled unless explicitly enabled for this process. Disabling the fallback closes the listener and revokes capabilities. The isolated LAB remains unchanged; permanent removal of the old bridge/inbox is deferred until physical acceptance. CB-US06 adds the shared production-drain acceptance matrix, exact-source certificate-pinned APK trial, and the manual end-to-end matrix below.

No live Firefox, Nexus, Android device, or release qualification is implied by source checks.

## US04 — physical admission evidence

Use the hosted debug APK from the exact source commit. Install it yourself, launch Cinderbox, enable installation approval, configure the API key, then select two distinct files which are not already protected by an existing download/review. Use the supplied script v2.6.0 with legacy extension disabled and RemoveAfterDownload off. The verifier never installs APKs, launches activities, injects NXM URLs, accesses browser data, or changes app storage.

Run twice from the repository using ADB (physical ARM64 API 36, debug package; an emulator or release build is not sufficient). Substitute actual values and repeat the same arguments both times:

```sh
python scripts/devtool/cbus04_physical_acceptance.py before --serial DEVICE --source FULL_COMMIT --apk-sha256 APK_SHA256 --browser org.mozilla.firefox --target 123:456 --target 123:457 --baseline cbus04-baseline.json --attest-userscript
```

Manually run the two-file batch in Firefox; confirm external app opening if asked, wait for both exact files to appear in Cinderbox Downloads. Then:

```sh
python scripts/devtool/cbus04_physical_acceptance.py after --serial DEVICE --source FULL_COMMIT --apk-sha256 APK_SHA256 --browser org.mozilla.firefox --target 123:456 --target 123:457 --baseline cbus04-baseline.json --attest-userscript
```

Use a fresh baseline filename per trial (no overwrites). A pass requires a fresh durable browser UUID per selected exact file and the corresponding native Nexus job UUID, with matching device, installed APK digest and browser version. The report contains only redacted IDs, status, hashes and browser version. The source-to-APK relationship and actual script version/operation are operator-attested; the verifier does not inspect Firefox or independently prove which script generated the intent. It proves admission, not successful download, archive verification, installation, or complete user journey. Run additional manual trials for duplicate requests, browser refusal, foreground interruption, restart, missing API key and expired authorization; record outcomes separately without keys or URLs. A failed or interrupted trial is not a pass.

## US05 — migration and fallback

Standard NXM is the production default. Disable/remove the old extension in Firefox yourself; Cinderbox cannot manage browser add-ons. The temporary legacy Settings toggle is off on process start, does not start pairing by itself, and is deliberately separate from the standard route. Enabling it restores access to historical pairing/inbox diagnostics; opening an exact file still uses standard Nexus navigation. Turn it off to revoke the listener and its capabilities. Existing inbox records are preserved. LAB uses its separate package/port and remains available for historical qualification. Delete legacy infrastructure only after the physical matrix succeeds.

## US06 — end-to-end acceptance (hosted synthetic + physical)

The production runtime and JVM scenarios now execute the same serial drain. The API36 synthetic roster also drives that drain against isolated real Android preferences, the native journal and review queue; it checks exact UUID continuity, retry-required provider failure, tamper rejection and restart recovery. Existing isolated LAB install/rollback qualification remains separate. None of these tests exercises live Nexus or Firefox.

For the physical trial, download the **cbnx06-exact-source-debug-apk** artifact from the successful **CB-NX06 Physical Acceptance Evidence Contract and Debug APK** workflow on the exact US06 commit. The workflow requires the existing persistent debug signer. Extract the ZIP, retain the source and signer attestation JSON files, and check installation compatibility. Never uninstall or clear an existing Cinderbox installation merely to make a debug APK fit. If the matching signer is unavailable, stop rather than replace the app or lose its data. The verifier is read-only and the operator decides whether to install the APK.

Use the same arguments for both operations, substituting actual SHA/serial/file IDs. With the artifact directory, the verifier independently hashes the local APK, cross-checks both CI attestations and checks the installed APK hash. Trust the artifact only when downloaded from the exact successful GitHub workflow; local JSON is not a standalone cryptographic proof of CI provenance.

```sh
python scripts/devtool/cbus04_physical_acceptance.py before --serial DEVICE --source FULL_COMMIT --artifact-dir PATH_TO_EXTRACTED_ARTIFACT --browser org.mozilla.firefox --target MOD:FILE1 --target MOD:FILE2 --baseline cbus06-trial1.json --attest-userscript
```

Run the intended batch manually in Firefox. Check that both file IDs appear in Cinderbox Downloads, then run the same command with `after` instead of `before`. Repeat with a fresh baseline if interrupted. The verifier reports admission only, not a successful installation.

### Physical acceptance matrix (operator records each result; pending until observed)

| Scenario | Expected observation |
| --- | --- |
| Two distinct valid files, same mod | Both fresh exact UUIDs correlate to native jobs; verifier reports NATIVE_ADMISSION_OBSERVED |
| Batch of distinct files, different mods | All selected files appear; no silent omissions; use 2–8 targets per verifier trial |
| Repeat an already protected exact file | No second protected native job; explicit duplicate or review-pending result |
| Browser requests external app opening; deny once | No native admission for the denied file; retry using actual Nexus UI |
| Return to Firefox or background Cinderbox during batch | Already received requests remain tracked; unreceived requests are not falsely reported |
| Interrupted network or missing Nexus API key | Native admission not falsely asserted; restore configuration and use a new link |
| Expired authorization | Refused or requires fresh link; no raw NXM URLs in notes |
| Restart Cinderbox after a queued/interrupted transfer | Fresh authorization or verify-only state; no silent installation replay |
| Approval enabled; valid harmless mod | Review receipt and exact identity visible before operator approval; actual install and game inventory separately checked |
| Review rejection or invalid archive | No unintended install; existing synthetic rollback gates stay green |
| Legacy extension disabled and pairing toggle off | Ordinary userscript flow works without pairing or loopback |

Do not deliberately overload live Nexus; capacity and failure injection belong to the synthetic tests. Record only pass/fail, redacted file/job IDs and relevant statuses; do not paste Nexus keys, cookies, raw URLs or unfiltered logs. Permanent bridge/inbox removal is a follow-up only after the physical matrix is successful. No release or physical qualification flags are changed by this implementation.
