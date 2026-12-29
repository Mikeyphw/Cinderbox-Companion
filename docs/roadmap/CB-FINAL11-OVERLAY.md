# CB-FINAL11-O1 — Floating game console

Cumulative on FINAL11; no remote push. Console → Floating console requests Android's
Display over other apps special access only after a deliberate tap. After granting it,
return to Companion and tap again to start. Open Cinderbox normally. The overlay is a
platform application overlay, not an injected game surface, and remains visible over
other apps until explicitly closed or the screen turns off. It does not monitor app
usage, require root/LSPosed itself, launch the game, or ask for storage access.

- Compact flat dark surface, monospaced severity-colored output, live status, shared
  pause/resume, follow latest, scroll back, and accessible icon labels/long-press tips.
- Drag the title to reposition, drag the lower-right icon to resize, or tap minimize
  for a movable 56 dp terminal bubble. Tap bubble to restore. Expanded size, position,
  and 35–100% surface opacity persist. Text/icons stay opaque. The bubble remains
  readable. Minimum size is clamped to usable screen bounds, with display/config
  changes updating the fit. Touches outside the overlay can reach the underlying app;
  touches inside are for console controls (not a click-through mode).
- One foreground service, one reference-counted FINAL11 engine lease, even minimized
  so history stays current. Console screen and overlay share the same pause state and
  source. No second reader. Notification provides Stop; close button, permission
  revocation, screen-off, and service shutdown remove the window and release the lease.
  No boot/background resurrection. No overlay in isolated lab.
- Read-only. No command bridge, quick settings tile, accessibility service, screen
  capture, app-usage detection or LSPosed hook. Android/OEM/game may suppress
  application overlays (especially protected windows); no bypass attempted.

## Validation

Host tests: 1,142 total, 1,137 passed, 5 skipped. Added pure JVM geometry cases and
synthetic native view test (no real overlay permission); neither was executed because
Gradle wrapper download fails with network unreachable. Android build, instrumented
test, overlay window permission/start, touch routing, opacity, resize, portrait/
landscape rotation, minimization restoration, provider continuity, notification/lock
cleanup and actual Android 16 Cinderbox visual behavior remain device qualification
requirements.
