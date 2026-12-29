# FINAL12 — Native command bridge

The bridge is an independent SMAPI code mod, built against Ekyso's Android SMAPI .NET 10 release. No game runtime or SMAPI binaries are redistributed or patched. It resolves the actual `SCore.Instance.RawCommandQueue.Add(string)` path and fails closed if the private API changes. Commands go through normal SMAPI parsing and per-screen execution; acceptance is not an execution receipt.

Android Binder replaces the proposed loopback TCP transport: Companion exposes only a versioned `ContentProvider.call`, validates the OS-assigned UID and calling package `com.game.cinderbox`, and disables the lab variant. There is no network listener, shared-storage credential, or shell command surface. The mod accesses managed Android APIs already provided by Cinderbox. The provider requires explicit opt-in in the Console screen per Companion process. Queue capacity is one outstanding request, without replay; expiration, session changes and ambiguous results are visible. The bridge only drains work on an active game tick. Restart Companion or disable the switch to revoke command submission. Binder caller identity trusts the installed Cinderbox package, not arbitrary APKs claiming compatibility.

The main screen and overlay share the same broker. Overlay focus is explicitly acquired for command entry and returned on send, Back, disconnect, minimization or close. Live logs remain independent of the command bridge. The build can bundle the bridge ZIP; installation runs through the normal reviewed archive queue (not silent direct writes). Restart Cinderbox after approval; the bridge is a normal profile-controlled mod and must be enabled in the selected profile.

## Qualification still required

- Compile against the pinned release, verify the APK and bridge archive; run Android/JVM tests.
- On Android 16 with original Cinderbox, confirm provider visibility and Binder calls from the managed runtime; if the launcher cannot resolve the provider, add an explicitly paired localhost fallback rather than weaken identity checks.
- Test help, an unknown command, quoted arguments, and a third-party mod command on title screen and in a save. Verify actual log output, not only the queue receipt.
- Test process death, background game, profile switching, keyboard/overlay focus, permission revocation and safe disconnect. No LSPosed required by design.
