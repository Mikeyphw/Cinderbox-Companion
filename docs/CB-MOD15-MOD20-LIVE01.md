# External inventory, offline browser batches, updates and Live Updates

- Inventory: watch rename parents and re-observe visible inventory periodically; use manifest identity/metadata to reuse parsed rows. Changes to the physical enabled state reconcile the selected profile; unrelated profiles are not rewritten. Mutations retain authoritative transaction checks.
- Batch import: use Downloads or Local Mods to pick ZIP parts, share them from a file manager, or select a browser export directory. Browser HTML, images and catalog settings are optional; nested ZIP, 7z and supported RAR payloads are normalized into regular SMAPI archive reviews. A batch containing ambiguous IDs, malformed payloads, unsafe names or an exceeded safety budget is refused, not partially silently installed. Multipart archive selections retain earlier successfully staged parts if a later part fails. No pairing or live Nexus request is required.
- Advisory offline metadata: use a versioned JSON sidecar or the legacy inert JSON block in Mods.html. Only attach catalog details to manifests with matching Nexus UpdateKeys. Never execute the page or trust its download links. Missing/invalid metadata does not prevent archive import. The original archive review/approval and snapshot/rollback remain authoritative.
- Update checking: refresh manifests including disabled paths, deduplicate IDs, use detected runtime versions if available, request bounded chunks and only replace durable update observations on successful aggregate response. Match the selected mod's actual UniqueID and exact manifest version rather than trusting listing labels. Dot-only source folder changes are recognized, but physical replacement must target the newly observed exact folder. Bundled replacements must refer to existing unique IDs, may not downgrade companions or change pinned versions, and are checked against required dependency edges.
- Version comparison: shared dependency and update comparator supports dotted/hyphenated SMAPI prerelease tags and numeric suffixes (including StardewUI unofficial mushymato.0 → .1).
- Android 16: system ProgressStyle notifications for active downloads/transfers and mod operations, with promotion requested subject to device support and user settings. No custom overlay. Legacy Android uses ordinary progress notifications. Compile SDK 36; target SDK remains unchanged.
- Limitations: encrypted, multi-volume, unsupported RAR methods and archives exceeding configured limits are rejected. Device-level permission, provider, process-death and notification-promotion evidence is required before qualification.

## Root/symlink research: intentionally not enabled in this change

The companion and the main Cinderbox app (`com.game.cinderbox`) are separate
processes. A path substitution in one Java method does not establish that
native/managed filesystem calls in Cinderbox's game runner use the new path.
Android shared-storage FUSE may not expose real POSIX links; a bind mount in the
root shell namespace is not proof that the app's mount namespace sees it.
`/data/local/tmp` is shell-owned and SELinux-confined; root's ability to create
a link there does not establish that Cinderbox's UID/context can traverse or
read it. A bind mount does not itself change SELinux labels or ownership.

First collect the installed Cinderbox APK/build identity, the game process(es),
their mount namespace IDs, UID/SELinux contexts, and current Mods mount
visibility. The read-only `scripts/cb_root_mount_probe.sh` can collect those
facts on a rooted device while Cinderbox is running. Check actual file access
from an app-context test, not from root. Then use a disposable private
POSIX-filesystem fixture to qualify symlinks and an isolated mount-namespace
bind. A production module would require exact version/process admission,
game-stopped deployment, mount visibility checks in the actual runner, explicit
restore, and no change to the existing shared-storage library until verified.
No permissive SELinux, world-writable directory, permanent bind mount, unsafe
symlink traversal, or APK hooking is introduced by this change.

## Follow-up audit and qualification

- Actual upstream SMAPI comparison behavior was inspected at
  `Pathoschild/SMAPI@c4f7ec04b6f76a3d221f4202a4adf2777a4ea2ae`.
  Alpha, beta, rc and unofficial prerelease tags are orderable; malformed
  versions still require review. Regression tests retain genuinely unknown cases.
- Native and userscript cached status, individual-file chooser, and all-disabled
  update actions use the same identity/version policy. A listing's mod version
  can identify a candidate even when its file packaging version differs; the
  actual archive manifest remains the authority.
- A large browser transport ZIP can produce multiple bounded native review
  parts instead of failing merely because their combined payload exceeds one
  install transaction. Different selected files for the same mod are separate
  reviews; duplicates inside one archive remain invalid. Limits: 4 GiB browser
  transport plus 64 MiB overhead, 8 GiB total inflated payload, 24 native parts,
  3,000 files per part, 128 MiB per member, 1 GiB per native archive. A single
  mod exceeding the transaction budget remains unsupported.
- `scripts/cb_root_symlink_fixture.sh` is an optional additional **root-only**
  isolated feasibility test. It creates a private mount namespace, verifies a
  real symlink and bind using a temporary marker under /data/local/tmp, and
  removes the bind and fixture. It refuses if namespace isolation/private
  propagation cannot be established. It is not an application-context test or
  persistent root module. Run it only on a device that you control with root.
