# CB-MOD24 — inventory reconciliation

Stock/local inventory continues to use the SQLite index and exact physical
transaction witnesses. Direct file-observer changes are scoped to affected
manifest boundaries (including nested categories), with an independent 30 s
foreground coverage sweep that cannot be postponed by scoped events. Stat
evidence includes ctime where available, and complete metadata passes rotate a
bounded 16-manifest content audit to detect equal-metadata edits even on
providers that suppress notifications. Explicit refresh/rebuild reads all
manifests. No asset-tree scan is needed for display.

ROOT/SHIZUKU shared-storage display observations now send bounded prior stat
evidence to the fixed-root privileged worker. It independently enumerates
manifest boundaries and returns texts only for new, changed or audited
manifests. Strict installation/health operations retain their original full
witness paths. Invalid or removed manifests disappear from verified rows;
read/identity failures revoke confirmation instead of treating an incomplete
view as empty. Stable IDs are preserved using directory evidence, never by
guessing from duplicate UniqueIDs. Stock active membership remains guarded by
the existing DataStore compare-and-set; root selection is independent.

Private root inventory is a separate advisory read-only observation. Updated
KernelSU module 0.3.0-alpha.2 adds a fixed root_inventory command. It checks the
existing root lock and catalog, current slot/manifests, and unrecognized
object/slot names, not mod asset trees or mutable configs and caches. Missing,
renamed or modified private manifests and untracked slots produce counts; no
root pointers, profiles, permissions or user files are changed. Old retained
slots with trusted baselines are not duplicates. The root settings Check
private inventory action authorizes the foreground polling session; a successful
explicit root operation or enabling root mode also starts it. A denied,
incompatible or unavailable module stops polling until the next explicit
action. Stock rows still drive verified plans; private-only files are not
silently imported/admitted. Native/bind activation guards remain unchanged.

Hosted JVM and shell qualification exercise real temporary directory changes,
nested renames, dot/legacy suffix state, manifest version edits, stale entries,
bounded audit, and private catalog drift. Handset FileObserver and KernelSU
mount-master behavior require physical qualification.
