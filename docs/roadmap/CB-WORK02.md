# CB-WORK02 — Workplace lifecycle and isolation

* Local Library, Profiles, Updates, Health and Backups share a lazily created
  main-entry model. Discover Explore, Search, Categories and Saved share a
  separate lazily created model; neither owns the other model.
* Initial navigation uses the remembered tab rather than briefly entering
  Library first. Library inventory is loaded on demand; the cache is reused
  on tab switches. A completed installation publishes a consecutive delta
  of its committed destination mods, including automated downloads. Other
  mutations invalidate the cache. A missed/conflated revision causes a fresh
  inventory observation when needed, not an unsafe delta merge.
* Local archive review is started by the advanced review flow or Downloads,
  not by model creation or opening Library. Preview/commit still revalidate
  the exact archive and affected destination folders independently of cache.
* Discover starts online catalog work only when entering an online tab or
  explicitly requesting results; Saved can open from local bookmark metadata.
  Installed badges are explicit optional enrichment. A local mutation
  invalidates enrichment without starting another scan.
* Catalog query/category survive saved-state restoration; provider filters
  retain the existing persisted store. The tab-local control and list scroll
  state remain Navigation/Compose state. Results are shared in memory only.
* Cold-start automatic Steam saved-session recovery is deferred until Steam
  workspace access (or explicit legacy Steam routes). An activated or
  previously connected session retains reconnect/background behavior.
  Steam authentication does not gate local mod operations. The app update
  check is an explicit switcher action, not a startup request.
* Changes made outside Companion are observed by explicit Refresh installed
  mods or existing fresh destructive-operation guards. This is not a filesystem
  watcher or evidence of archive safety. Health scans remain explicit.

Acceptance: source tests examine lifecycle boundaries and strict review
separation; the isolated device review test exercises cached installation
delta and explicit rescan against an unrelated invalid manifest. Hosted
Android execution and physical performance measurement are separate evidence.

Next: CB-WORK03 — installation adapters.
