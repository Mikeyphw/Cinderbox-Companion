# Material You contrast hotfix

- Use Android 12+ dynamic dark color schemes automatically; Android 11 and
  earlier, previews, and unavailable dynamic resources use the established
  fixed dark fallback. Keep the user's previously approved dark-only mode.
- Provide an explicit default on-background foreground at the root; custom
  Modifier.background surfaces no longer inherit a platform black default.
- Contrast-check opaque foreground/background Material roles (4.5:1 target
  for ordinary text), and bind custom surface/accent colors to the active
  scheme. Selected containers use onPrimaryContainer, not onPrimary.
- Use dynamic colors in the native floating console and launch/system bars.
  Low floating-overlay opacity intentionally composites with the game and
  cannot guarantee a fixed contrast ratio against arbitrary game content.
- Keep semantic warning/error cues and existing navigation, permissions,
  commands, and storage behavior unchanged. No layout redesign.
- Host, JVM, and device regressions test theme wiring, incorrect dark-green
  pair correction, foreground pairs and platform/fallback selection. Actual
  wallpaper palettes, OEM behavior and physical-device visual inspection
  are not qualified by host tests alone.
