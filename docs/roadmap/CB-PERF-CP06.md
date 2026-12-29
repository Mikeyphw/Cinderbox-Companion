# CP06 — Texture and map patch optimization

Cumulative Cinderbox Performance 0.6.0. Opt in separately:
- `cb_cp_visual texture on`
- `cb_cp_visual map on`
- Restart Cinderbox. Use `cb_cp_status` for the active flags, reason and counters.
- Use the same commands with `off`, then restart, to disable.

Supported: exact CP 2.9.1 build/MVID already qualified by CP03–05 and the Android SMAPI
reference MVID embedded by the pinned release packager. An unrecognized signature,
foreign owner, or known overlapping optimizer refuses admission. Texture and map
installation failures are isolated. Non-CP SMAPI calls remain original.

## Texture
SMAPI already decodes raw texture data through its cache and uses pooled temporary buffers.
For a CP image overlay with at least 256 pixels, scan the exact contiguous source slice
using validated packed RGBA layout (vectorized when available). If all alpha bytes are
255, the original SMAPI Replace branch is equivalent to Overlay and avoids GPU GetData,
temporary merge-buffer rental, and pixel-by-pixel blending. The existing SMAPI bounds
checks and upload still execute. Mixed or transparent pixels, subtract, invalid source
slices, tiny regions and uncertain call stacks retain normal behavior. No texture
objects, GPU data or mutable pixel classification are cached.

## Map
Cache original SMAPI tilesheet normalization results only inside a verified CP
PatchMap call. Exact ordinal input keys; 512 entries, 1024 chars per key/value;
clear on capacity or disable. The original normalizer supplies all misses. No map
graphs, tile IDs, layers, animated tiles or properties are cached. All map composition,
tile/layer creation and copy order remain original. Valid CP warp strings take an
allocation-free span validator with the original current-culture integer and character
rules; all invalid inputs reach CP's unchanged validation and diagnostics.

## Qualification
Managed contracts cover slice boundaries, opaque/transparent/partial-alpha pixels,
vector tails, overflow checks, bounded exact-key cache, and warp parity across
cultures. The hosted Android-reference packager builds the adapter and runs the
cumulative tests. Actual Android GPU/map integration and representative large-pack
cold/warm timings remain device qualification; no FPS or speedup claim until measured.
