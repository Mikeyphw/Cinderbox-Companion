# CB-FINAL02 — Five primary destinations

## Implemented

- Replace the workspace selector and changing tab rows with one compact toolbar
  and five persistent, icon-only tabs: Game, Mods, Discover, Saves and Console.
  Accessible names, selected semantics and minimum touch-target height remain.
- Keep all fifteen existing route IDs. Secondary destinations are contextual
  toolbar actions owned by the relevant primary destination. Overview and
  Settings remain overlays; downloads and Activity keep their direct actions.
- Game and Saves are independent; the Console uses the real read-only SMAPI
  document viewer with no redundant embedded back button.
- Migrate the previously persisted active route, reject unknown and overlay
  startup destinations, and keep typed parent navigation requests working.
  Selecting a primary icon opens its root instead of a secondary tool page.
- Update the route-policy unit tests, source qualification checks and real
  activity navigation instrumentation to cover the new contract.

## Qualification

Host source checks exercise route ownership and compatibility. Android build,
The full host suite ran 1,094 tests: 21 failures and 5 skips, with the exact
same failing tests as merged master (95408ec). No new host regression failures.
instrumented navigation, actual screenshots at compact widths and physical
device acceptance are still required. The existing hosted qualification remains
an isolated offline test, not a real game or physical storage test.

## Next

Consolidate remaining legacy screen controls and spacing using device evidence;
finish the storage provider and recovery model for Mods/GameFiles. The Console
remains explicitly read-only until a Cinderbox-specific session-bound command
transport is proven on-device. Android SMAPI runtime and Android Stardew
compatibility remain out of scope.
