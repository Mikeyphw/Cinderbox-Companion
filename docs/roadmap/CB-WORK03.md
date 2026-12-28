# CB-WORK03 — Game installation adapters

WORK03 introduces an installation-backend boundary without changing the actual
managed game installation or the existing download/review transaction format.

## Implemented adapters

| Backend | Inspect game | Manage mods | Bind local saves | Steam game deployment | Loader setup |
| --- | --- | --- | --- | --- | --- |
| Cinderbox | Yes | Existing guarded flows | Existing guarded flows | Existing verified workflows | Existing guarded flows |
| Other game folder | Read-only | No | No | No | No |

A capability means that the backend implements the operation, not that access,
integrity, game idleness, compatibility or user approval is established.

The managed backend is a single fixed DI instance. Local mod file management,
Nexus download admission, service execution, exact-file evidence and profile
save binding use role-based paths supplied by the installation adapter.
The general mod view model delegates game-session observation to the same
backend. Layout invalidation is keyed to the backend identity; Cinderbox keeps
its existing migration UI and migration events through a compatibility facade.

Cinderbox-specific game setup uses the existing lab-aware path provider and
package observation; the Steam service still independently checks its fixed
destination, recovery checkpoint and update interlock. Its actual Steam/SMAPI
release and transaction implementations are deliberately not generalized.

Installation Health separates the managed backend from an explicitly inspected
external game directory. The inspection preference cannot redirect even the
existing debug download preference. Changing text does not automatically
rescan; the explicit Rescan action observes the selected path. The existing
independently reviewed verified repair feature is not an adapter selection.
The lab has no external inspection path and still resolves the managed paths
inside its private root.

## Deliberate scope

There is no arbitrary writable custom Mods folder, live adapter switching,
new game launcher, cross-installation profile sharing or journal migration.
Those require per-installation persistence and ownership qualification first.
Existing Cinderbox journals, retained snapshots, profiles, pending downloads,
migration, and mandatory archive review remain bound to the same backend.
No root, mount, symlink, external permission, or network action is initiated
by selecting an inspection folder.

Verification: local source boundary regression tests, existing review/cache,
organization, update and discovery source gates; JVM adapter fixtures and
isolated Android refusal test are available to hosted runtime qualification.

Next: CB-WORK04 — native Local Mods workspace expansion.
