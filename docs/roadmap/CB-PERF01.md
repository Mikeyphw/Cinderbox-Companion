# CB-PERF01 — performance framework foundation

## Source and release contract

Independent SMAPI mod, built in the Companion repository against the pinned Android
SMAPI release 4.5.2.5 used by FINAL12. The archive contains only our DLL and manifest.
The APK bundles it as an optional reviewed archive; no direct writes to the game,
no automatic installation, no change of profile state, no root dependency.
Use the Console's **Review performance mod installation** control, approve in Mods,
enable in the selected profile and restart Cinderbox. The future Performance
workspace will replace this temporary entry point.

## Implemented diagnostic foundation

- Stable mod identity: Mikeyphw.CinderboxPerformance, version 0.1.0.
- Eight adapter inventory groups, including Content Patcher, SpaceCore,
  Alternative Textures, Farm Type Manager, Custom Companions, world, NPC and graphics.
- Exact SMAPI manifest IDs, loaded version strings and case-insensitive matching.
- Conservative potential-overlap hints for UltraSmooth and PureBinarySave:
  these are package-name hints, not proper Harmony ownership verification.
- Missing, DetectedUnqualified and PotentialOverlap statuses. No compatible
  executable adapter is claimed or enabled at this phase.
- Read-only `cb_perf_status` SMAPI console command with schema-versioned log
  output; no network listener, file IPC, reflection or per-tick polling.
- Console Bridge is optional for the runtime; FINAL12 enables remote access
  only where independently qualified.

## Qualification

Local source contract tests are not runtime tests. Hosted .NET compilation and
pure-C# compatibility tests run with the existing pinned reference package.
Physical Android validation: install through review, enable selected profile,
launch game, verify log and command output; test missing framework, installed
framework and coexistence with UltraSmooth/PureBinarySave. Confirm zero patches.
No FPS or RAM improvement claimed in PERF01.

## Subsequent overlays

PERF02 bounded baseline profiling, PERF03 Performance workspace, PERF04 shared
cache, PERF05 Content Patcher, PERF06 texture manager, PERF07 Alternative
Textures, PERF08 SpaceCore, PERF09 spatial indexes, PERF10 Farm Type Manager,
PERF11 NPC scheduling, PERF12 Custom Companions, PERF13 compiled maps and
expansions, PERF14 rendering, PERF15 sprite composition, PERF16 machine
simulation, PERF17 Android budgets, PERF18 profiles, PERF19 coexistence
qualification, PERF20 regression and performance qualification.

Future adapters must verify exact supported version and method signatures,
detect conflicting Harmony owners, apply independently and fail closed; use
benchmark evidence before enabling any optimization by default.
