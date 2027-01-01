# Console Bridge 1.4.0 — CB-SC10-HF01–HF03, SC11–SC13

The bridge keeps the mod ID, command queue, chat and authenticated Companion transport from 1.3.0. No additional mods are required.

| Scope | Change |
| --- | --- |
| HF01 | Optional native `KeyboardInput.Show(string,string,string,bool)` returning `Task<string>`: poll on the game update thread, reject invalid input, preserve cancel/draft, discard stale menu results. |
| HF02 | Direct `Began(int,int)`, `Held(int,int,int)`, `Ended(int,int,int)` callbacks, normalized by the current game UI scale. |
| HF03 | Named full-screen virtual-joypad exclusion; optional pre-input hook only if removable; suppress forwarded synthetic mouse input when direct events are bound. |
| SC11 | Taller mobile targets, command field, compact layout, dynamic bounds and optional suggestions. |
| SC12 | Swipe owner capture, movement threshold and line scrolling, history draft restoration and Unicode-aware backspace. |
| SC13 | Optional reflection binding, no bundled dependencies, desktop keyboard/mouse and gamepad fallback, bounded failure diagnostics and disposal. |

## Evidence and limitations

The supplied SoManyElements 1.3.0 and SoManyToolbars 0.10.3 DLL metadata and call instructions establish the method names, signatures and coordinate normalization. They are not included in the build. The Cinderbox runtime itself was not supplied, so the semantics of exclusion coordinates, ordering against other mods, and availability of a removable pre-input hook must be verified physically. If the hook is add-only, the bridge deliberately avoids installing an unremovable hook. The named exclusion and native menu remain active when supported.

The existing managed fixture suite includes synthetic Cinderbox ABI types for the mobile paths. No simulated fixture is a physical-device result.

## Device matrix

Install the updated APK and replace the old bridge (one copy only). Verify the startup version is 1.4.0.

- Title and pause menus: tap the entry, tap the field, paste a command, cancel and reopen, then explicitly run `help`.
- Input: tap once and verify one action. Swipe output and return to Latest. Test gamepad/physical keyboard. Close while the native keyboard is open, then reopen; old text must not appear.
- Geometry: UI scale 0.9, 1.0 and another supported scale, landscape and resized viewport; verify no hidden buttons or joypad activity behind the console.
- Repeat with Better Keyboard, SoManyElements, CinderTap and SoManyToolbars active, then without them. Verify touching game controls works again after close.
- Confirm chat and Companion command transport still work; provide SMAPI-latest.txt with sensitive command arguments removed if necessary.

## 1.4.1 pointer hotfix (device report)

The 1.4.0 entry was drawn after the vanilla cursor, and the presence of direct-touch events incorrectly disabled physical mouse presses. 1.4.1 explicitly reads the UI-scaled mouse position, renders the native cursor after the entry/modal, and accepts physical mouse and direct touch concurrently. Mouse forwarding to the open menu is coalesced for two update ticks so a matching direct touch is not executed twice; the pre-input handler consumes only captured direct gestures, not every mouse click. The initial press cannot activate a control in the newly opened menu.

The managed fixtures verify cursor draw order, mouse-only and direct-only title entry, mouse pause entry, physical mouse editor access, deduplication in both event orders and modal mouse history navigation. Actual Android cursor composition and input ordering still require a retest on the reported device.

## 1.4.2 sprite entry (unpublished)

The user-supplied 162×75 PNG is embedded unchanged, with two 81×75 source rectangles. Draw at natural UI size; preserve the current game UI transform and batch, without resetting sampler state. Use the same rectangle for rendering and hit testing, and repaint the native cursor last. A held mouse or direct touch displays the pressed frame; activation occurs on release inside the entry. A game-tick mouse-state fallback covers mobile bridges which omit the release event. Hover or a held direct touch exposes the SMAPI Console tooltip after 450 ms. If the graphics device changes, dispose the old texture and reload it once; failure falls back to the text entry. Existing native keyboard, command execution, touch deduplication and pause/title ownership remain unchanged.

Local fixtures cover both source rectangles, exact destination/hitbox, draw order, device replacement, texture load failure, drag-off, mouse-only and direct-touch opening, and the no-release-event fallback. Real-device rendering and input remain to be qualified.
