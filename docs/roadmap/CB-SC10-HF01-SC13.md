# Console bridge 1.4.0 — mobile input

Cumulative delivery: CB-SC10-HF01 (native text entry), HF02 (direct touch),
HF03 (exclusion and duplicate prevention), SC11 (mobile layout), SC12
(gesture scrolling and draft-preserving history), SC13 (optional runtime and fallback).

The command queue, primary-screen guard, mod ID and poll protocol are unchanged.
No bundled mod DLL or game assembly is distributed or required. Independent
runtime feature discovery uses the Cinderbox ABI observed in the supplied
SoManyElements 1.3.0 and SoManyToolbars 0.10.3 DLLs: `KeyboardInput.Show(string,
string,string,bool)` returning `Task<string>`, `DirectTouchEvents.Began/Held/Ended`
with two/three/three integer arguments, and `VirtualJoypad.SetUIExclusionZone`
(two- and three-argument variants) / `RemoveUIExclusionZone`. The toolbar's
UI-space exclusion convention (third argument true) and its raw-touch / UI-scale
normalization are used independently. Runtime resolution is optional and failures
leave the standard menu input and small fallback keyboard available. No global
pre-input handler is registered; only the named launcher/modal zone is published.
Touch and mouse events are deduplicated conservatively during a finger gesture
and briefly afterwards, so simultaneous physical mouse input during a touch can
be ignored. The direct events do not provide a finger ID on Began: overlapping
presses cancel the ambiguous gesture rather than guessing.

## Single device smoke test

Install the new `CinderboxConsoleBridge` folder in place of the old one (do not
keep both copies). Start Cinderbox; the startup `CB_CONSOLE_BRIDGE` record should
show `version=1.4.0`, `native_console=ready`, `mobile_keyboard=native`,
`mobile_touch=direct` on a matching build. A fallback marker is diagnostic, not
an error requiring any bundled mod. Check the following in one session:

1. Tap SMAPI Console on the title screen. Tap the command field; enter/paste
   `help`, cancel once, then confirm and tap Run once. Confirm exactly one result.
2. Scroll command output with a swipe and a physical wheel (if available); verify
   a drag off Run does not execute. Check Prev/Next restores an unsent draft.
3. Close, load a save, reopen from the pause menu, repeat a tap and scroll at the
   preferred UI scale. Verify no action leaks to joystick/gameplay behind the
   console. Close and verify original game controls are restored.
4. Check the log for `native_keyboard_failed`, `native_touch_zone_failed`,
   `native_touch_zone_remove_failed` or `native_console_*_failed`.

Device keyboard presentation and event ordering are runtime-specific. Managed
fixtures exercise the ABI, lifecycle, deduplication, cancellation, fault fallback,
scale conversion and cleanup; they cannot prove the actual Android IME or hardware
mouse forwarding. The fallback keyboard stays hidden by default, can be shown by
Keys or tapping the command field, and is shown on native-keyboard failures when
screen space permits. Desktop keyboard/gamepad control remains supported.
