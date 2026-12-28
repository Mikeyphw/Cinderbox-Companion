# CB-WORK01 — Three-workplace shell

The primary shell now opens Local Mods / Library. The switcher remembers the most
recent tab of each workplace (including cold starts); the inner Navigation Compose graph saves/restores
tab entries, with the existing parent detail, permission and review routes intact.

| Local Mods | Discover Mods | Steam & Saves |
| --- | --- | --- |
| Library | Explore | Saves |
| Profiles | Search | Cloud |
| Updates | Categories | Backups |
| Health | Collections | Game files |
| Backups | Saved | Account |

Overview, Settings, Downloads, Installation Health and Operation Center remain
explicit global destinations. The established route keys mods, saves,
game_download, home, settings and the legacy parent discover destination remain
available. Only the active workplace's five bottom tabs are shown. Global
settings/overview use normal back navigation.

This overlay is navigation and routing, not a new catalog or loader backend.
Health opens the existing explicit diagnostic flow; mod backups read existing
snapshots, using confirmation and the existing restore operation. Collections
opens Nexus in a browser; dedicated Steam Cloud, save-backup and Account tools
route to existing guarded flows. WORK02 will consolidate per-workplace service
and view-model lifecycle, WORK03 introduces installation adapters, and later
workplace overlays expand the native presentations. The existing parent detail
routes return to the saved tab; full cross-workplace detail stacks and persistent
query/filter state across process death are not yet claimed.

Production mod detail omits old global bottom navigation; the legacy component
remains available to historical synthetic visual tests. No auto installation,
Steam login, root permission or external link is triggered by the shell itself.
