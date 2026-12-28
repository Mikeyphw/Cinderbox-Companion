# CB-FINAL05 — Provider-aware archive transactions

Base: merged CB-FINAL04, master 4a29e94f60c0a7858633632e732588c3d7f41649.
This cumulative checkpoint adds the actual Root and Shizuku archive transport to the
previous provider-pinned transaction foundation and reviewed removal. No release.

## Implemented in source

- App-private M9 journal and verified retained snapshots, separated from the fixed-root
  physical prepare/commit/rollback/cleanup engine. Schema-2 journals bind provider and
  filesystem root identity; direct-only schema-1 recovery remains supported.
- Root launches a fixed installed-APK app_process class with inherited request and response
  descriptors. Shizuku service version 5 adds a dedicated ParcelFileDescriptor transaction;
  the existing generic save operations and folder-organization endpoint are unchanged.
  No arbitrary source path, command or app-private journal path is passed to the worker.
- Versioned binary framing, relative paths, case/path/type validation, bounded entries,
  1 GiB incoming data, 128 MiB per incoming file and 4 GiB exported original data.
  Large payloads are spooled in files rather than put into Binder transaction parcels.
- Privileged manifest-only inventory, category validation, destination inspection, merge
  shape and destination fingerprints use the same chosen provider as the commit. The
  worker revalidates installed/incoming manifest identities before staging and rejects
  category replacement and unrelated mods. Unrelated malformed manifest records remain
  warnings at review when their identities do not match the incoming mods.
- User must explicitly acknowledge that both games are closed for privileged install;
  privileged automatic install is disabled. Worker independently checks both process
  names, uses the existing shared cross-process lock for prepare, commit, rollback and
  cleanup, and checks game status during commit. A process observation is not a lease
  against the user launching the game after the check.
- Original mod trees are streamed back into app-private transfer files; the companion
  verifies their hashes and retains snapshots before publishing the journal. The worker
  verifies staged/live bytes with the physical engine. Clean replace and merge retain
  config preservation. Interrupted commit retains the provider-bound journal unless
  verified rollback completes. No provider switching after review approval.
- Seven JVM wire tests and two source tests added for framing, case/path rejection,
  bounded transfer, provider scope and explicit confirmation. Prior seven JVM tests
  from the foundation are retained.

## Remaining / qualification boundaries

- Root/Shizuku **archive installation, update and replacement** are wired, but Android
  compilation, Kotlin JVM runtime tests, real Binder FD/Root app_process transport,
  permissions/SELinux, timeouts, process death and device smoke are unqualified here.
- Reviewed removal is implemented for Direct, Root and Shizuku. The detail screen
  binds the exact mod UID/version, folder, provider, root identity and byte digest;
  requires an explicit stopped-game confirmation; exports and verifies the snapshot;
  then publishes the same journal before staging the original directory. Recovery
  restores the original only through its pinned provider and refuses collisions.
  No generic privileged recursive deletion endpoint is introduced.
  Profiles, game deployment, snapshot restore and SAF writes remain outside this lane.
- Interrupted remote prepare before an app-owned journal is published may leave a hidden
  reserved staging workspace. It cannot rename live mods until a separate commit; a
  future explicit orphan-inspection/cleanup path should handle these workspaces rather
  than guessing ownership or deleting them blindly.
- Library and detail display can use the authorized privileged manifest inventory;
  strict direct mutation/profile inventory remains separate.
- No device/release policy was relaxed. Physical Android 16 acceptance is still required.
