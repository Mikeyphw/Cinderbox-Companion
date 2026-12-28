# CB-WORK07 — Cross-workspace Operation Center

A global Activity entry exposes a read-only, typed-routing operation dashboard
from every workplace. Workspace and status filters cover Local Mods, Discover
Mods, Steam & Saves and system activity. Persistent download status, archive
head/backlog markers and saved dependency selections are observed on an IO
dispatcher only while the dashboard is resumed, with a two-second refresh and
manual refresh. No archive promotion, content hashing, installed-mod scan,
network login, retry or recovery is performed by the dashboard. Dependency
navigation opens the existing queue's explicit dependency panel.

Process-local, reference-counted telemetry covers reviewed mod installations,
organization/bulk changes, snapshot restoration, profile switching, save sync
preview/transfer, backup creation and restoration. Sync outcomes update live.
Existing transaction and review guards remain the authority. Durable queue
states and recovery checkpoint markers are not proof of a running or completed
transaction; retained reviews and journal categories can overlap. No user
identities, paths, filenames, raw errors or credentials are exported. The
existing status-only schema is preserved, and filters do not alter the export.

Next: CB-WORK08 — end-to-end workspace hardening and device/visual qualification.
