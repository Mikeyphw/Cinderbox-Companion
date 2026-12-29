# Optional in-game Generic Mod Config Menu support

Cinderbox Performance 0.6.1 exposes all seven existing CP01–CP06 preferences through
the optional Generic Mod Config Menu API. No console access is required.

Open GMCM from its title-screen or in-game entry point and select **Cinderbox Performance**.
The JSON mode dropdown has Off/Profile/Replay; the six toggles cover include memory
cache, condition/token expressions, patch evaluation, persistent patched-asset cache,
opaque texture overlays and map optimization. Save persists the existing config.json
schema. Reset restores the existing safe defaults (Profile, hot include cache on,
other optimizations off). A status section shows actual session admission and pending
restart needs; reopen the menu to refresh it.

JSON mode and hot-cache changes can affect future operations immediately when the
CP01/02 adapter was already installed; enabling it from an uninstalled state requires
restart. Replay cannot bypass existing conflict guards. Initial load is not replayed
retroactively. CP03–CP06 changes are saved in-game but apply on full Cinderbox restart;
the menu never hot-installs or removes Harmony hooks. The console commands remain
available and use the same config fields. GMCM absence or API failure does not disable
the performance mod. The mod archive still contains only our manifest and assembly.

Managed tests exercise real registration callbacks via a fake GMCM API, complete field
coverage, defaults/reset, staging, failed writes, enum normalization, and current-config
refresh. Android menu rendering and real API proxy activation require device verification.
