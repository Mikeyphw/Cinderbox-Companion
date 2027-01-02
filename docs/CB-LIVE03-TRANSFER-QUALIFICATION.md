# CB-LIVE03 — Android 16 Live Updates and transfer lifecycle

## Implementation

- Native mod download notification controls are bound to the exact job **and**
  a process-local attempt token. Old notifications cannot affect a new job or
  a resumed attempt of the same job. The token is not a Nexus bearer URL and is
  not persisted.
- A paused-only queue has an ordinary ongoing notification, no progress bar
  or promotion request, and exact Resume/Cancel actions for one paused job.
  Resume starts at byte zero with the existing in-memory authorization.
  While another transfer runs, its controls take priority. Remaining paused
  entries are available in Downloads.
- Validation/install has no Pause/Cancel controls. The original transaction
  admission, approval, exact file checks, rollback and provider identity
  remain authoritative. Explicit transfer cancellation is distinct from
  system shutdown.
- Android 15+/16 dataSync timeout on the mod downloader atomically reconciles
  its own journal records: queued/downloading/paused -> INTERRUPTED;
  validating/installing -> VERIFY_REQUIRED. Terminal and unrelated records
  are not changed. No automatic download or installation replay. Steam
  downloader timeout removes its service notification, preserves recovery
  data and blocks late progress from overwriting the timeout outcome.
- SMAPI and Cinderbox installer/download notifications deduplicate unchanged
  presentation percentages. In-app settings support returning from permission
  and promotion settings, including when Live Updates are already enabled.
- API 36 uses platform ProgressStyle when an active operation should display
  progress; older Android uses the standard progress notification.
  Android decides promotion; eligibility is not proof of a status-bar chip.
  No custom overlay, notification-listener permission, or forced user setting.

Paused jobs retain process-local authorization only for the lifetime of the
service. Android can terminate it, including when its dataSync time budget is
exhausted; interrupted jobs then need fresh exact-file authorization.
No platform timeout limit is changed. Root-storage and game mutation
qualification remain separate.

## Hosted qualification

Existing CB-NX02 API36 emulator lane includes the closed 23-test roster.
The new tests check synthetic posted progress/pause/resume/removal, platform
promotion eligibility and exact journal timeout recovery. The isolated
emulator is granted ordinary notification permission; no real device
permission is modified. The JVM tests exercise stale attempt/phase controls.
An API36 emulator pass does not establish OEM promotion behavior or physical
Nexus transfer behavior.

## Physical qualification (one session)

Install the hosted debug candidate and matching Android test APK. Make sure
no real transfer or install is active before running the synthetic fixture:
it uses a separate notification tag/channel and cleans up after itself.
Allow notifications in Companion settings; allow Live Updates in Android
settings if the ROM exposes the option. From a computer with ADB, or Termux
with an already configured authorized ADB connection:

    adb shell am instrument -w -e class com.sdvsync.notifications.CbLive03NotificationDeviceTest com.sdvsync.test/androidx.test.runner.AndroidJUnitRunner
    adb logcat -d -s CBLIVE03:I

The fixture logs only SDK/promotion permission and the platform's actual
promotion flag; it does not capture other notifications. A promoted flag is
evidence of OS promotion, not a screenshot or a guarantee that a particular
OEM renders a chip.

With a disposable mod archive and download-only approval enabled:

1. Begin a native exact-file transfer; background Companion and inspect the
   Android notification/status-bar presentation, then reopen via its tap.
2. Pause from notification. Confirm the exact job is paused and no active
   progress chip remains; resume from notification and confirm it restarts
   at byte zero with the same journal ID.
3. Queue two different files. Cancel one active transfer, confirm the other
   is unaffected and verify old controls cannot affect the new transfer.
4. Let an archive reach review. Confirm the transfer controls disappear and
   the archive stays in review; no automatic installation should occur.
5. Toggle Live Updates promotion off and on through system settings during
   a disposable transfer; regular progress remains available when promotion
   is denied. Disable normal notifications only if comfortable restoring the
   setting; verify Downloads remains usable.
6. With a disposable transfer paused or active (never during installation),
   stop the app using Android settings, then reopen. Confirm the exact job
   is INTERRUPTED and requires fresh authorization; no silent restart.
7. Check concurrent import/SMAPI/Cinderbox progress when convenient; each
   should have its own notification and disappear on completion.

Record Android version, ROM, permission/promotion state, actual chip
visibility, journal outcomes, and any unexpected foreground notifications.
Do not shorten global foreground-service timeouts on a personal phone.
Timeout behavior is checked by synthetic journal tests; real OEM process
timeout/kill behavior still requires qualification.
