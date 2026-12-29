# FINAL11C — Local inventory cache and log sharing

- Routine display scans enumerate current mod boundaries without reading assets. Content-addressed manifest parse LRU is bounded (12,000 entries, estimated 32 MiB); current folder names, enabled state, and config presence are always re-observed. It is process-local; no stale persisted inventory is trusted. Re-entry, manual refresh, and existing transaction revision notifications invalidate the UI view. Exact transaction review/recovery continues with fresh data. Legacy disabled-folder migration retains its existing path.
- The listing no longer calculates all mod folder sizes, and unmeasured sizes are explicitly labeled.
- Explicit confirmed full current log upload (8 MiB maximum, UTF-8) to the upstream SMAPI.Web `LogParserController.PostAsync` route, using the URL-encoded `input` form field. No upload on console polling. The success redirect must be HTTPS on smapi.io with a 32-character hexadecimal log ID. No redirect following or automatic POST retry.
- Direct and explicitly selected SAF documents/folders, fixed-root Shizuku read-only descriptor and Root fixed-purpose reader support whole-log upload; no arbitrary privileged pathname. Session history remains local and is not a substitute for a full log.
- The full console shows upload progress and returned URL, and explicitly copies it into Android clipboard. Existing live read loop and overlay continue unchanged.
- Android compilation, actual upload, and physical device behavior require hosted/device qualification.

Upstream protocol: https://github.com/Pathoschild/SMAPI/blob/develop/src/SMAPI.Web/Controllers/LogParserController.cs (blob 9af4af4b431ab7b325320ea87757b2bb39410b40).
