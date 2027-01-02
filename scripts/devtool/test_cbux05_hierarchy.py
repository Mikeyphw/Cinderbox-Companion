"""CB-UX05 source integration and actual SQLite category constraints."""
import re
import sqlite3
import unittest
from pathlib import Path
ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def read(path): return (ROOT / path).read_text()

class HierarchyContract(unittest.TestCase):
    def test_folder_rows_are_flat_and_use_stable_keys(self):
        for name in ("MyModsScreen", "ModManagerScreen"):
            screen = read("ui/screens/" + name + ".kt")
            self.assertIn("items(state.folderProjection.rows", screen)
            self.assertIn("localFolderRowKey(it, duplicateIds)", screen)
            self.assertIn("LocalFolderHeader(row.group", screen)
            self.assertIn('contentType = { if (it is LocalFolderRow.Header) "group" else "mod" }', screen)
        ui = read("ui/screens/LocalFolderControls.kt")
        for marker in ("TriStateCheckbox", "ToggleableState.Indeterminate", "model.changeFolderMembership(group",
                       "Select entire", "group.deployedEnabled", "onLongClick"):
            self.assertIn(marker, ui)

    def test_physical_virtual_projection_has_no_io_and_whole_group_scope(self):
        source = read("mods/LocalFolderHierarchy.kt")
        for forbidden in ("java.io", "listFiles(", "ModFileManager", "dataStore", "android."):
            self.assertNotIn(forbidden, source)
        self.assertLess(source.index("for ((index, mod) in all.withIndex())"), source.index("for ((index, mod) in matching.withIndex())"))
        self.assertIn("byId[key]?.size == 1", source)
        self.assertIn("revealMatches || expansion.expanded", source)
        self.assertIn("LocalFolderGrouping.HOST", source)
        self.assertIn("LocalFolderGrouping.DEPENDENCIES", source)
        self.assertIn("node.eligible.toSet()", source)
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        self.assertIn("fullSort?.sectionStarts ?: result.sectionStarts", read("ui/viewmodels/LocalLibraryProjection.kt"))
        self.assertIn("old.folderProjection.visibleMods.map", vm)
        self.assertIn("state.folderScope != fileManager.verifiedInventoryScope()", vm)
        self.assertIn("check(eligible == requests.keys)", vm)

    def test_category_schema_additive_and_scope_bound(self):
        src = read("mods/LocalInventoryIndex.kt")
        ddl = re.findall(r'db\.execSQL\((?:"""(CREATE.*?)"""|"(CREATE[^"]+)")\)', src, re.S)
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.execute("PRAGMA foreign_keys=ON")
        for triple, single in ddl:
            if "CREATE TABLE categories" not in (triple or single):
                db.execute(triple or single)
        db.executemany("INSERT INTO scopes VALUES(?,?,?,?)",[("root1",0,0,1),("root2",0,0,1)])
        category_ddl = next(a or b for a,b in ddl if "CREATE TABLE categories" in (a or b))
        db.execute(category_ddl)
        db.executemany("INSERT INTO categories VALUES(?,?)",[("root1","Empty"),("root2","Empty"),("root1","Empty/Sub")])
        self.assertRaises(sqlite3.IntegrityError, db.execute, "INSERT INTO categories VALUES('absent','X')")
        db.execute("DELETE FROM scopes WHERE scope='root1'")
        self.assertEqual(db.execute("SELECT * FROM categories").fetchall(),[("root2","Empty")])
        self.assertIn("oldVersion == 1 && newVersion == 2", src)
        self.assertIn("removedCategories.isNotEmpty() || addedCategories.isNotEmpty()",src)
        self.assertIn("actualGeneration == (prior?.generation ?: 0L)",src)
        self.assertNotIn("DROP TABLE",src)

    def test_empty_categories_use_existing_boundary_observation_and_confirmed_receipts(self):
        direct = read("mods/DirectInventoryObservation.kt")
        self.assertIn("reviewManifests(root,subtree, observedCategories, scopeCache)",direct)
        self.assertIn("prior!!.categories.filterNot",direct)
        worker = read("fileaccess/PrivilegedArchiveWorker.kt")
        self.assertIn('"inventory", "display-inventory"',worker)
        self.assertIn("observedCategories = categories",worker)
        manager = read("mods/ModFileManager.kt")
        self.assertIn("InventoryIndexPolicy.categoryPostimage(snapshot.categories, moves)",manager)
        self.assertIn("previous?.categories != categories",manager)
        self.assertIn("categoryPostimage = categories",manager)

    def test_folder_actions_pin_scope_and_selected_paths(self):
        ui = read("ui/screens/ModOrganizationDialog.kt")
        self.assertIn("inventory.scope == openedScope",ui)
        self.assertIn("expectedScope = observed.scope, expectedPaths = paths",ui)
        self.assertIn("deleteCategory?.let { path ->",ui)
        manager = read("mods/ModFileManager.kt")
        self.assertIn("bindingFor(archiveBackend(inventory.provider))?.key == request.expectedScope",manager)
        self.assertIn("bindingFor(archiveBackend(inventory.provider))?.key == approved.request.expectedScope",manager)
        policy = read("mods/ModOrganization.kt")
        self.assertIn("ids.all { counts[it] == 1 }",policy)
        self.assertIn("== request.expectedPaths",policy)
        self.assertIn("Category contains installed mods",policy)

    def test_expansion_is_scoped_and_persisted_without_io_on_filter(self):
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        self.assertIn('folder_expansion_:$scope:',vm)
        self.assertIn('putStringSet("$key:exceptions", expansion.exceptions)',vm)
        self.assertIn("FolderExpansion(expand)",vm)
        self.assertIn("remapFolderExpansion(request.expectedScope, plan.steps)",vm)
        projection = vm.split("private fun updateDisplayedMods()",1)[1]
        self.assertNotIn("fileManager",projection)
        self.assertIn("state.folderExpansion",read("ui/viewmodels/LocalLibraryProjection.kt"))

if __name__ == "__main__": unittest.main()
