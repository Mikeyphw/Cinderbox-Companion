# CB-UX10 — Real-device qualification and release handoff

**Implementation ready; physical acceptance pending.** All CB-UX01–09 changes
are included. A Git push or successful host/Android CI build is not a physical
qualification. Publication, automatic install and release authorization remain
disabled. The user's Android 16 device and configured shared-storage providers
must be tested by the user/test operator; CI cannot simulate that evidence.

## 1. Get the exact candidate

Run the existing manual **Build Debug APK** workflow on the reviewed branch SHA.
It builds/tests/lints the app and builds the matching instrumentation APK; both
signers are checked. Get these artifacts from the **same successful run**:

- `debug-apk`: APK, M3_PROVENANCE.json and M13 qualification receipt.
- `m14-androidtest-apk`: matching instrumentation APK.

Then dispatch **CB-UX10 Physical Qualification Kit (prepare only)** on the same
commit with the canonical build run ID and confirmation `CBUX10_PREPARE_ONLY`.
It checks the remote workflow/run/source identity and downloads those exact
artifacts. Download `cbux10-qualification-kit` from that preparation run:
CBUX10_KIT.json contains both SHA-256 digests, signer, source and build run ID.

Verify the run on GitHub and check the package hashes against the receipt.
The kit is a build self-report, not cryptographic GitHub attestation. Do not
replace a production app or uninstall, clear data, grant root, or alter real
game/mod/save files automatically. Use a separately authorized dedicated
Android 16 test installation with backed-up disposable copies. Debug and
release signing may differ; do not force a migration across signing identities.
A release build requires separate signing/attestation and acceptance under
the existing R40/R41 process; this debug packet cannot qualify that binary.

## 2. Read-only device binding and checklist

After explicitly installing the matching app and test APK on the dedicated
device, use a desktop with adb or an authorized Termux wireless-debugging session.

```sh
adb devices
SESSION=cbux10-20261229-01  # choose a fresh label
SERIAL=YOUR_AUTHORIZED_ADB_SERIAL
KIT=/path/to/CBUX10_KIT.json
mkdir ux10-evidence
python3 scripts/devtool/cbux10_qualification.py probe --kit "$KIT" \
  --session "$SESSION" --serial "$SERIAL" --output ux10-evidence/before.json
python3 scripts/devtool/cbux10_qualification.py template --kit "$KIT" \
  --session "$SESSION" --providers direct shizuku --output packet.json
```

Replace the provider list with **every provider actually used** (direct, saf,
root, shizuku). The read-only probe checks Android API >=36, QEMU flags, package
presence and exact installed APK byte hashes; it refuses split APKs and unknown
hashes. No serial/path is retained in the receipt. Probe indicators and an
operator attestation are not hardware-backed proof of physical identity.

Use an old supported build signed by the same key for the migration baseline;
record its APK SHA-256, take a recoverable backup, and record the old settings,
profiles, enabled/disabled folders, and saves before upgrade. Do not downgrade
or replace production to manufacture this test. Run each scenario on each
configured provider using isolated or disposable data, including real
shared-storage paths and actual Cinderbox/SMAPI integration. Stop for unexpected
game activity, permissions, stale witnesses or recovery. Never deliberately
kill a process or interrupt live Steam/game data outside the disposable fixture.

Complete the scenario entries in packet.json: each requires a distinct, sanitized
evidence file (notes with steps, observed results and checksums/screenshot/trace
where appropriate), result `pass`, and reference
`{"file":"direct-migration.txt","sha256":"<sha256sum>"}`. Do not mark pending,
failed, or skipped work as pass. The template explicitly covers migration,
provider errors, optimistic toggles, hierarchy, profiles, crash recovery,
mod install/dependency queues, saves, Steam sync, game update/repair, console,
overlay, deletion and Cinderbox/SMAPI compatibility. Use only a test Steam
save/account where permitted; keep remote and local recoverable originals.

## 3. Repeatable performance evidence

Follow [CB-UX08 qualification](CB-UX08-PERFORMANCE-QUALIFICATION.md) and collect
two distinct raw instrumentation runs across its 523/1000/2000-row fixtures,
on the authorized target. Add each as
`{"run_id":"unique-id","raw":{"file":"ux08-1.raw.txt","sha256":"..."}}`
to `synthetic`. Synthetic timings do not prove real UI latency.

On the actual 523+ mod library, for **each provider** capture at least two
independent performance runs with a Perfetto frame timeline and 30+ samples
per metric. Record gesture-to-visible frame, physical settle, warm navigation,
and actual folder-rename timing separately, not projection CPU proxies.
Collect before/after CBUX08 inventory counters during the warm toggle sample.
Cold initial or deliberate rebuild scans are separate from that sample.

Each JSON file referenced by `performance` must contain:

- `provider`, unique `run_id`, `session`, `source`, `app_sha256`,
  `device_key` (from the before probe), and `mod_count` >=523.
- `trace`: distinct sanitized Perfetto evidence file reference.
- `samples_us`: integer microsecond sample arrays for `toggle_visible`,
  `warm_list_visible`, `profile_visible`, `folder_rename_settle`,
  `toggle_settle`, `profile_settle`.
- `warm_toggle_scan_delta`: all six counters `full_display`, `scoped_display`,
  `strict_inventory`, `catalog_inventory`, `direct_manifest_reads`,
  `direct_manifest_bytes` must be zero.
- `frames` >=120, `late_frames`, `lost_frame_callbacks` (zero),
  `refresh_hz`, `pss_kib`, `peak_pss_kib`, `read_bytes`, `write_bytes`,
  `battery_percent`, `thermal` (nominal/warm/throttled). Obtain I/O and memory
  from the same run, note measurement method in trace-side notes. Do not
  fabricate frame counts or use duplicate traces for the independent runs.

The reviewer compares p50/p95/p99, p95 budgets 50/200/100/300ms respectively,
late-frame fraction (investigate >5%) and thermal conditions. These are
diagnostic thresholds; physical presentation, stable 60 FPS where supported,
and process-death recovery require visual and storage evidence. Keep Compose
unless repeatable traces show the renderer is the actual bottleneck.

## 4. Finish and review (no release side effects)

```sh
python3 scripts/devtool/cbux10_qualification.py probe --kit "$KIT" \
  --session "$SESSION" --serial "$SERIAL" --output ux10-evidence/after.json
# Add before/after file references, prior APK SHA, and truthful operator attestation.
# Compute sha256sum for each evidence file; references use filename only.
python3 scripts/devtool/cbux10_qualification.py assess --kit "$KIT" \
  --packet packet.json --evidence-dir ux10-evidence \
  --providers direct shizuku --output CBUX10_REVIEW.json
```

The checker rejects mismatches, duplicate files, missing providers, failed or
incomplete scenarios, insufficient repeats, unexpected scan work, degraded
frame evidence, and APK/run/session identity mismatch. It returns
REVIEW_REQUIRED or INVESTIGATION_REQUIRED, never an automatic PASS For Release.
Raw measurement and manual scenario claims are not independently authenticated;
an operator must review the evidence and privacy before sharing (strip paths,
tokens, mod identifiers, device serial, Steam identifiers). Do not commit real
device logs, screenshots or save files. Resolve all investigations, obtain
explicit release sign-off and follow existing signed candidate policy before
any publication enablement. No policy flags are changed by the tools.
