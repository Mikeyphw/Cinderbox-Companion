# CB-ROOT05 — seamless root integration (0.2.0-alpha.1)

Based on physically successful ROOT04-HF04: 28/28 hashed mod links loaded by
SMAPI (27 DLL mods plus one content pack), 11/11 previous fixture read/link
checks. This is a new cumulative implementation, not a new physical pass.
The module ID and existing library/catalog/journal paths are unchanged.
Install alpha.1 over ROOT04 alpha.4 and update Companion; no migration or
deletion of existing private versions is required.

## A / C — storage engine and native profile workflow

The normal local profile selector gains an opt-in stock/root storage switch
and Play. Root mode uses the existing named profile identities but holds
separate logical membership in Companion-private preferences; the original
stock membership and physical dot states remain independent. Row and group
toggles and profile switching route through the common gesture validation
and never invoke the stock deployment worker in root mode. Enabling a mod
includes required dependencies; disabling removes dependents. Duplicate
or missing identities and unsafe source paths are refused. Profiles remain
editable while no root operation is in progress; switching selection is
metadata-only, with deployment on launch. New stock installs are not
implicitly added to an existing root selection; select them in the normal
mod list. This prevents updates or dot changes from overriding user choices.
Explicit stock mode preserves the previous deployment workflow.

## B — automatic incremental source synchronization

Play submits a verified v2 plan (exact parsed manifest and SHA-256 of
each source manifest). Requires direct access to the normal desktop Mods
manifests. The backend refuses changed/mismatched manifests before import.
The new sync_launch action detects changed source manifests and asset-only
metadata changes, automatically performs the existing three-way merge and
publishes an atomic catalog only after the complete profile succeeds.
Existing slots acquire a root-only source metadata witness after a complete
content snapshot; the first launch after upgrading may need to verify all
selected source assets once. Unchanged slots skip content hashing/copying.
The witness covers the source directory and file identity, mode, size,
mtime/ctime and names; if batch stat is unavailable or the witness changes,
use a full source snapshot. A metadata witness is not a cryptographic content
proof for edits that can preserve all metadata: use the explicit full
verification action for those or after restoring backups. No change to root
ownership, MCS, executable mode, or private-copy verification safeguards.
Old catalog and versions are retained on conflicts. A change to the SMAPI
manifest after Companion prepares the plan fails closed. No global mounts,
recursive permission repair or automatic SELinux changes.

## D / E — one-tap preparation, progress and activation

Play opens the existing qualified Cinderbox launcher only after syncing
the selected mods. A user-initiated non-exported foreground service owns
the operation through navigation/background activity. It emits per-mod
completion, scan counts and copied entries/bytes into the existing Android
16 Live Updates ProgressStyle notification builder; older platforms receive
ordinary progress. A final dismissible Ready notification/toast is shown
only after the backend confirms ACTIVE and READY. The OS and notification
permission determine whether the promoted Live Update appears. If denied,
the in-app receipt remains accessible. No root operation starts on app boot
or composition. Service is not sticky; interrupted operations rely on the
backend journal and lock, not automatic rerun. No arbitrary commands in
profile data.

## F — recovery

The existing kernel operation lock, isolated mount guard and exact receipt
recovery are retained. Stale receipts from a different boot or confirmed
vanished namespace are retired automatically on next launch. Live or
unverified sessions are refused; never force-stop gameplay just because
a new profile was selected. Explicit Stop/recover remains under root
settings. Existing APK pin and ownership/MCS checks remain mandatory.
Stock mode never silently replaces a failed root launch.

## G — original launcher investigation

The previous exact-APK/SMAPI audit found the exported launcher and native
game activity, but no supported forwarding of SMAPI_MODS_PATH or --mods-path.
The successful bind requires an already-created, correlated launcher process
namespace before the game's own Play action. A background poller cannot
guarantee this race and a global bind is not acceptable. Native launcher
icon interception and automatic invocation of Play are not admitted; would
require a separately qualified supported launcher integration or APK-specific
hook, with update requalification. This release deliberately leaves the
stock launcher untouched.

## Physical acceptance (one user flow)

1. Close Cinderbox, install cumulative module and updated Companion.
2. Local Mods: choose root storage, select the already imported profile, Play.
3. Observe progress and Ready notification; press Play in Cinderbox.
4. At title screen save a reversible mod setting. Confirm private persistence,
   original stock permissions and recovery on the next normal exit/launch.
5. Verify a same-manifest asset update and a conflict using harmless fixture
   files before enabling the entire library. Host tests are not handset
   qualification. Never open a valuable save with a reduced profile.
