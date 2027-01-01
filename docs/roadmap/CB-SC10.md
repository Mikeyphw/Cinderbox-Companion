# CB-SC10 — Native title-screen and in-game SMAPI console

Console Bridge **1.3.0** retains the previous mod UniqueID, chat namespace,
and Binder protocol. The new menu is a runtime-generated subclass of the
loaded game's IClickableMenu. Only the bridge DLL/manifest ship; neither
private game references nor synthetic test types are distributed.

## Operation

- At the settled title screen use the corner **SMAPI Console** button or F8.
- In a loaded save use F8 while free, or the button on the pause menu.
- Controller right-stick click opens from title/pause; D-pad moves focus,
  A activates, B closes and shoulder buttons scroll.
- Type ASCII commands using a physical keyboard or the on-screen keyboard.
  Enter/Run submits, Tab completes a command name, Up/Down or Prev/Next
  recall session history. No command replay occurs automatically.
- Commands and Live log tabs display bounded command activity and the actual
  log path resolved from the running SMAPI process. The latter reads at most
  64 KiB per second, only while open and following the latest lines, off the
  game thread. Older/Newer/Latest and scroll wheel navigate the retained
  history. Long lines are shortened in the viewport.
- Title commands go through SMAPI's native queue; commands that require a
  loaded save remain subject to their own prerequisites. Only primary local
  screen 0 is supported. Closing/replacing the owning menu cancels a pending
  local callback; no network or Binder execution is required.
- No Android IME integration is asserted: the built-in keyboard is the
  Android touch fallback. On a very small UI viewport the keyboard may be
  hidden; use a larger viewport or physical keyboard. No persistent history.
- The button is anchored in a corner away from G-Core's centered Settings
  button and avoids known native title-button bounds. Third-party overlay
  collision and platform-specific input must be checked on-device.

## Acceptance — one ordinary session
1. Replace the old bridge with 1.3.0. In SMAPI's startup log confirm
   `CB_CONSOLE_BRIDGE ... native_console=ready`.
2. On the fully settled title screen open Console; run `help`. Check native
   output and the callback receipt. View Live log, scroll older, then latest.
3. Try a nonexistent command; check rejection. Confirm a normal vanilla
   title action and G-Core Settings still work after closing Console.
4. Load the save, open the pause screen and tap Console; try history,
   suggestions, touch keyboard, F8 and (if available) gamepad navigation.
5. Close and use `/smapi help` in chat. Confirm Companion command delivery
   continues to work independently. Export SMAPI log if any step fails.
6. Confirm no repeated capability errors and no native-console log reads
   while closed. Physical Android UI, title state, split-screen, and touch
   delivery remain device acceptance gates.

The hosted fixtures exercise the emitted subclass, output model, bounded
log reader, runtime graphics dispatch and SMAPI-shaped native parser. They
are not a substitute for Cinderbox's actual game/graphics runtime.
