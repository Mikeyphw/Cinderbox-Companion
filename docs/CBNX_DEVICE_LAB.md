# Cinderbox Device Lab — real device testing

The old CB-NX06 isolated lab intentionally uses app-private synthetic files and has no storage, root, Shizuku or real NXM privileges. Do not use it to test an actual Steam installation. The **Device Lab** is a separate debug APK, not an upgrade of that isolated package.

| Build | Package ID | Game data | Permissions |
| --- | --- | --- | --- |
| Isolated lab | com.sdvsync.cbnx06lab | Private fixtures | Restricted |
| Device Lab | com.sdvsync.cbnxdevice | Normal Cinderbox paths | Normal user-granted access |
| Main debug | com.sdvsync | Normal Cinderbox paths | Normal user-granted access |

In GitHub Actions, choose **Cinderbox Device Lab and Main Debug APK** and download **cinderbox-device-lab-apk** for side-by-side physical testing, or **debug-apk** for the main app. The former is signed with the existing pinned debug signer and contains its own source and checksum receipt. It must not be confused with synthetic lab evidence or a qualified release.

On the phone, enable All Files Access for the chosen app to manage the live shared-storage Mods directory. Root remains explicit opt-in. Shizuku permission and service binding are specific to the installed package; grant them again to Device Lab. Privileged save operations retain their existing allowlist; root/Shizuku do not independently grant the direct filesystem mod installer access to shared storage. The same Nexus account may need configuration in the separate app.

Device Lab and the main app have independent app-private state, but share live game files. Close the other app and stop active transfers before testing; back up the Mods folder and saves. If both are installed, select the intended app when Iceraven opens an NXM link. There is no automatic installation, permission grant, or physical qualification from CI.

The main app's canonical full build remains routed by the periodic/manual gate; this workflow explicitly runs it alongside the new Device Lab for relevant changes.
