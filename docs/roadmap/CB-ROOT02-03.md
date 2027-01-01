# Batch 3: CB-ROOT02–03 physical qualification

**No production storage migration.** Root creates one token-namespaced fixture inside
the existing Cinderbox private persistent files directory. It never changes
the app's directory permissions, SELinux mode/labels, APK, active Mods directory,
profiles, saves, or mount namespaces. The fixture contains a tiny synthetic
probe, not actual mods. Root-owned and chowned symlinks are separately tested.
All paths and device APK fingerprints must remain unchanged between two real
SMAPI processes. A successful root read is not a successful app read.

## Native Mods-path audit

The exact SMAPI 4.5.2.5 reference (SHA-256
a82e0f2d700b5f5acf50025c44ef7fc373d16c197ebbb63eaa02d8b8fb2a27b9,
MVID d3d336fe-23fc-4443-ac2b-86357d7d7daa) was directly inspected using
Mono.Cecil. Program.Start loads the --mods-path string (IL_002f), then
SMAPI_MODS_PATH (IL_008c), calls Constants.DefaultModsPath (IL_00c8)
as fallback, and calls SCore::.ctor(string,bool,bool?) (IL_00df).
SCore's constructor calls Constants.set_ModsPath (IL_00a9).
Constants.get_DefaultModsPath calls AndroidPaths.get_Mods.
AndroidPaths.Initialize accepts the Mods path passed by the launcher.
The matching upstream source is Ekyso/SMAPI-For-Cinderbox:
Program.cs blob c2e461aff9993e3c98cffed13b866cd49fb1de71,
Constants.cs 4eb101ecc3b89293984cb0598a14280aa0d00b46,
AndroidPaths.cs 6d5452ef15f498f46fda6731bf56c7e8ff485d51,
SCore.cs 01cc31b700f6530270edb182f81589c0a9e070e3.

These are viable **pre-initialization** interfaces, not proof that the installed
Android launcher invokes Program.Start or forwards an override. An exported
launch setting or exact launcher source/APK is still needed to choose a
controlled injection point. A later SMAPI mod cannot safely redirect its own
already-completed discovery. A Java LSPosed hook is not automatically a managed
.NET hook. No LSPosed or bind module is installed or proposed as qualified.

## Phone procedure (Termux, rooted device you control)

1. Execute the verified zipapp with `init` (default user 0) to create
   /sdcard/Download/CB-ROOT02-03. It creates a unique token and a token-bound
   CinderboxRootProbe02-1.0.0.zip. Install that temporary mod through Companion;
   don't enable duplicate copies. It logs the report once on GameLaunched.
2. Fully stop Cinderbox. Run:
   `python3 /sdcard/Download/CB-ROOT02-03/run.pyz prepare`.
   Root receives verified script and DLL bytes through stdin (no root execution
   of shared-storage scripts); writes only the new fixture. Stop on failure.
3. Open Cinderbox normally, wait for title, keep it running. Run:
   `python3 /sdcard/Download/CB-ROOT02-03/run.pyz capture first`.
   The default log is /sdcard/StardewValley/desktop/ErrorLogs/SMAPI-latest.txt;
   add --log with actual path if different. No save loading required.
4. Completely close/force-stop Cinderbox manually, open again to title, run
   `python3 /sdcard/Download/CB-ROOT02-03/run.pyz capture second`.
5. Run `python3 /sdcard/Download/CB-ROOT02-03/run.pyz assess`.
6. Optional separate native redirection: **only if the launcher exposes a
   supported pre-start Mods root override**, set it to
   /data/user/0/com.game.cinderbox/files/cb-root02-TOKEN/mods
   (substitute the actual token and user). The isolated root contains only the
   probe via one symlink. Launch to title, do NOT load a saved game, capture
   `redirect`, then restore the original launcher setting and fully close.
   If there is no supported override, skip this step. Do not attempt a live
   mount, change system-wide policy, or set an environment variable only in
   Termux and assume the Android process inherits it.
7. With Cinderbox fully stopped, run `python3 /sdcard/Download/CB-ROOT02-03/run.pyz cleanup`,
   then `assess` again. Remove only the temporary probe from the normal Mods
   profile with Companion. If cleanup refuses, preserve the receipt and ask for
   review, don't recursively delete anything. Share the latest assessment and
   root/managed receipts. Only a distinct process restart with matching UID,
   APKs, boot, SMAPI identity, SELinux context and stable fixture qualifies.
   A direct-link success alone does not prove loader traversal.

Different user or kit path: pass --kit before each subcommand; init --user N.
The standalone probe records actual Constants.ModsPath, launcher AndroidPaths.Mods,
the probe's loaded directory, and whether startup args/environment indicate
the fixture. Root03 requires actual Mods root and loaded directory to match,
plus read/identity proof. Root02 can independently pass UID-owned links even when
root-owned links fail; permissive SELinux does not qualify. Production storage
and bind-mount admission are always false in this batch.

## HF01 recovery (Android grep compatibility)

A physical Android 16 receipt reported NO_APP_PROCESS and stderr
`grep: bad regex ... {1,256} ... invalid repetition count(s)`.
The fixture fingerprint was already emitted. HF01 replaces the regex with
an ASCII shell allowlist and explicit length check. Use the verified HF01
zipapp against the **same** existing kit, then `capture first --retry-failed`.
Only the precise failed receipt paired with this diagnostic is recoverable,
and its identity/fingerprint must match prepare. Both original receipts
are moved to a uniquely named subdirectory, not deleted. Capture is read-only;
do not rerun init/prepare, reinstall the probe, or clean up the fixture.
Continue subsequent captures with HF01. No physical access is asserted
until a correlated managed and root capture succeeds.

## HF02 — controlled link labeling

Physical R2 evidence: both private direct reads passed and both root-owned
and root-created app-owned relative/absolute links were denied across two
SMAPI launches. Cinderbox ran with MCS level s0:c13,c257,c512,c768, its
existing files directory had the same categories, and all root-created
fixture links had only s0. This is a label mismatch, not proof of causal
policy until the controlled test completes.

Initialize a **new** session with `init --label-links` in a previously absent
kit directory. With Cinderbox stopped, prepare the new fixture. The root
script derives the full context from the existing app-owned files directory
and requires enforcing mode and an app_data_file context with MCS categories.
It invokes `chcon -h` only on the five newly created synthetic symlinks,
never on a directory, real Mods root, package parent or link destination.
Verify the original labels, changed link labels, unchanged labels of the
fixture targets and original parent, and fingerprint the labeled fixture.
Both captures and cleanup verify the five labels again; the offline assessor
requires their categories to match the actual managed process.

A new probe ZIP is supplied as before; alternatively keep the current
identical probe installed and run `cb_root02_probe <new token>` once on
each title screen. Reports for old tokens are ignored. Use the new kit path
with capture first, capture second, assess. No init/prepare on the old kit.
HF01 can still clean the earlier fixture using its original receipt after
Cinderbox stops. If a relabel is denied, retain the partial fixture and stop;
no global policy changes, recursive relabeling, or fallback chcon without -h.
