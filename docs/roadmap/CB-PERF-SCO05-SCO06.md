# SCO04-HF01–HF04 and SCO05–SCO06 (0.13.0-alpha.3)

Follow-up to the 0.13.0-alpha.2 physical run: 1107 reads, 27 source
observations, 1080 budget deferrals, 0 persistent plan entries, 0 compact
replays while CP JSON Replay was selected. DSV recursive Includes dominated
the sampled Include costs; nested timings overlap. No speedup attributed to SCO.

- HF01: native successful reads enqueue immutable source strings only. The bounded
  priority queue holds at most 2048 entries / 64 MiB, replaces queued revisions
  by pack/path, prioritizes roots, expensive reads and large source, and drops
  lower-priority work on saturation. A single low-priority worker drains after
  the second UpdateTicked; yields between documents. No lifetime 333 ms cutoff.
  Queue saturation, work duration and graph limits are observable; no worker
  touches mutable CP models, SMAPI APIs, live game state or content pack files.
- HF02: source plan revisions now store an explicitly serialized typed JSON string
  in the indexed checksummed CP store instead of arbitrary reflected JValue types.
  Include plans publish on first observation; small root plans on repeat; large
  roots on first observation. Count decode/publication failures independently.
  Prior phone evidence did not uniquely identify the exact failure category;
  the typed codec is an independent fix and actual publication/reopen is tested.
- HF03: exactly one replay is selected: CP adaptive tape/hot tree, SCO qualified
  lexical/immutable template, CP disk tree, then native parser. Both lanes share
  CP's source/settings/runtime digest; SCO keys are namespaced. A CP-negative
  identity may independently qualify a SCO representation against the native
  model. Slow disk hits may qualify a SCO template using an already native-qualified
  CP result; do not qualify a CP adaptive tape and SCO template on the same read.
  Misses/failed candidates fall back. No changes to default CP-only behavior.
- HF04: phase requests coalesce on the background worker; JSON serialization,
  graph aggregation, directory creation and atomic file replacement are off-thread.
  Phase reports describe the worker snapshot at publication, not an exact
  synchronous frame boundary. sco-latest.json is refreshed when analysis drains.
- SCO05: persistent ordered source templates, observed literal graph with repeated
  occurrence and bounded recursive traversal, scope/conditional/update metadata,
  native recursive Include parent/child observations when the pinned CP adapter
  is installed. Dynamic/multi-path resolution remains native. Repeated source
  may admit an immutable event tape, with exact model parity before reuse; every
  replay constructs fresh models. Compact lexical replay is separately qualified.
  No eager file reads, no flattening, no deduplication of actual Include instances.
- SCO06: source-level per-patch and per-definition symbolic scope plans; local
  names no longer leak across siblings; alias chain/cycle/ambiguity handling;
  earlier dynamic definitions retained in order; memoized lexical scans; inherited
  local-name candidates evaluated per observed Include path, not per global
  child identity. Unknown, external, argumented and context-dependent expressions
  remain opaque; aliases and local values are not substituted into CP input.

SCO05/06 implement structural template and dependency compilation; actual token
value evaluation, condition pruning, format migration and scheduling transforms
remain native/out of scope. Exact-model fixture parity does not prove gameplay
parity. Keep all existing CP and SCO settings; no new user flags, no console
commands. Collect SMAPI-latest.txt, CP09 report and sco-reports (including
sco-latest.json) after the next ordinary play session. No four-arm test required.
