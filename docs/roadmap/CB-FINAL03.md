# CB-FINAL03 — Destination-scoped storage diagnosis

User reported a local-storage error despite both root and Shizuku being configured.
The old privileged backends were save-only; the Mods and GameFiles views used the
direct File API regardless of that configured capability.

## Implemented

- Observe the actual directory and a real listing; do not treat an indeterminate
  File.exists as an empty or missing directory. Game download still requires the
  original direct write preflight and destination/transaction guards.
- Independent read providers for the fixed Cinderbox Mods and GameFiles roots:
  direct, already-authorized Shizuku, explicitly selected root, exact independent
  SAF tree grant. Only one provider's observation is displayed; inventories are
  never combined. Manual mode is not silently escalated.
- New bounded Shizuku IPC (service version 3) and root read-only commands: no
  arbitrary path arguments, only listings of these roots and Mods manifest reads.
  Reject traversal, user data symlinks and untrusted tree IDs. Existing save
  operations remain behind PrivilegedSavePaths; lab builds cannot use live providers.
- A limited/partial, bounded manifest preview remains available when strict
  editable inventory fails. No preview entries enter InstalledMod, update,
  profile or transaction approval state. Stale editable inventory is cleared on
  failed scans; cached direct access is revalidated on screen return.
- On an inaccessible Mods root, do not run automatic recovery/migration. A
  proven missing root with pending private journals requires review, not an empty
  inventory. Existing direct-access transaction/recovery rules remain intact.
- Show read provider and failures on the relevant pages, with explicit retry,
  exact folder selection and direct-access recovery actions.

## Qualification and limits

- Native policy tests cover exact tree classification, missing/unsafe roots,
  partial/failed listings, ambiguous names, limits, and privileged path scope.
- Existing host regression suite: 1,097 tests (three new checks passed), 21 failures and 5 skips;
  identical failing-test set to merged master b98ca56.
- Android SDK is not installed in the implementation environment. GitHub
  Android build and physical testing with real root/Shizuku/SAF are required.
  In particular verify Shizuku service upgrade/rebinding, permission revocation,
  root timeout, bounded manifest results, and rejecting unrelated storage.
- Root/Shizuku/SAF are read-only here. Actual mod writes and game deployment
  continue to require direct filesystem access and the reviewed transaction
  engine; a privileged read is never proof of write ability. Extending that
  transaction engine would be a separate qualification effort.
