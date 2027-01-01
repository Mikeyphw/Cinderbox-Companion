# SCO01–SCO04 in Cinderbox Performance 0.13.0-alpha.2
**Superseded for scheduling, cache publication, replay selection and SCO05–SCO06 by [the alpha.3 follow-up](CB-PERF-SCO05-SCO06.md).**

Base CP11/CP12 hotfixes: 34f9c13fc73bfcadcf944c307ed72b00b2a99078.

This implements the foundational SCO01–SCO04 source path; device qualification and SCO05–SCO14 remain pending.
The same mod ID/DLL/manifest and existing CP01–CP12 settings remain.
SCO is opt-in. Scope is CP-owned active content packs, no source modification,
no duplicate mod scans, no CP DLL replacement. One JSON hook is active at a time, scoped to CP content pack reads.
GetOwned adapter resolves interface implementation at runtime; on unqualified
shapes or foreign owners it leaves original packs alone.
The wrapper preserves native reads/writes, paths, translation and asset helpers.
Native errors propagate. Exact identity/asset invalidation behavior needs
physical qualification prior to default activation.

## Delivered vs planned
- SCO01: early adapter installation and conservative ownership checks.
- SCO02: virtual pack / mod content wrappers; compiled source replay via the
  shared CP hook or standalone serializer hook with exact settings qualification. When CP replay is active it takes precedence. No direct disk rereads.
- SCO03: bounded format-tagged ordered patch IR and source-only structural diagnostics for successful CP model reads.
  Unknown semantics remain opaque. Source diagnostics and parsing are native.
- SCO04: indexed persistent analysis (32 MiB/4096) and compiled (64 MiB/4096)
  caches; checksummed source/runtime keys, bounded history, scoped budget.
  Reuse CP10 disk index, no scan on each write. Cache source-only analysis of
  shared documents by exact source digest. Large analysis writes or repeated
  source; compiled source for repeated large reads or highly compactable first-use documents of at least 128 KiB. Bounded LRU hot tiers,
  individual history eviction, persistent negative admission, and capacity enforcement on reopen.
- SCO05/SCO06: observed literal Include graph retaining occurrence counts,
  cycle diagnostics, lexical token classifications and ordered-definition
  dependency counts (not a full CP lexer or a resolved graph).
- SCO07–SCO12: report static constant/HasMod/config/consolidation candidates,
  legacy and update-sensitive input; **no semantic pruning, config
  specialization, constant substitution, migration acceleration,
  patch consolidation or runtime evaluation scheduling activated**. These
  need the full compiler/effect and semantic qualification work, not just
  JSON model equality. No claims of a complete implementation.
- SCO13: one scoped serializer hook (shared or standalone); CP Replay mode takes
  precedence over SCO compiled replay. No duplicate compiled admission on
  CP Replay. Source-only report remains independent and budgeted.
- SCO14: source tests, managed fixtures, automatic phase reports; full corpus,
  hosted managed build, physical Cinderbox and save/gameplay benchmark pending.

## Experiment
Set this mod's config.json (merge only these keys):
    "SmartContentOptimizer": true,
    "SmartContentOptimizerReplay": true,
    "ContentPatcherMode": "Off"
Restart. Analysis alone: SmartContentOptimizerReplay=false. To disable both:
SmartContentOptimizer=false and restart. CP Replay takes precedence for
deserialization. Existing CP03–CP12 features remain independent.
SCO compiled JSON removes only whitespace outside strings and comments, preserving every field, escape, raw numeric literal, comment, order, and trailing comma. Duplicate keys or nonstandard syntax bypass replay. Admission requires at least 16 KiB source,
25% reduction, repeated occurrence (or at least 128 KiB and a positive sampled whitespace screen), budget and exact serialized native model
parity with same CP runtime MVID+SMAPI+Newtonsoft+serializer settings profile+culture.
Source identity and checksum validated on disk replay, fresh typed model each
time. This does not prove gameplay parity for any semantic rewrite, which
remains disabled. On failed replay use original native parser.
Analysis is opportunistic, capped at ~333 ms soft session budget, 4096 observed
documents and 2 MiB source; no eager scans of dormant Includes. Compaction
qualification uses ~200 ms soft budget. Budgets may overrun by one candidate.
Version-independent adapter probes shape, not universal compatibility:
standalone replay uses the exact audited native serializer profiles and exact runtime identity; unsupported shapes/settings/owners fall back.

Reports in mod folder sco-reports: game-launched, post-initialization,
save-loaded, day-started, returned-to-title. Automatic, no console needed.
Post-initialization means second UpdateTicked, not actual start-to-title time.
Use matched baseline/Off+SCO-off, CP-only Replay, SCO-only Off+compiled,
combined CP Replay+SCO (analysis only for overlapping JSON lane). Same save,
mods, native Cinderbox options; cold/warm runs and explicit performance/semantic
comparisons. Do not clear original mods. Physical device parity and timing
are unverified. No performance claim until measured.

Offline corpus command with matching SMAPI managed test references:
    dotnet run --project bridge/CinderboxPerformance.CPTests -c Release -p:SmapiReferenceDir=/path/to/refs -- --sco-corpus /path/to/extracted/Mods
The runner classifies root content and Changes-only candidate Includes; it is
not a reachable-patch inventory and cannot prove semantic/gameplay parity.
