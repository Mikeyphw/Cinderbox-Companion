"""CB-UX03 source integration and actual SQLite DDL constraints (host SQLite, not Android)."""
from pathlib import Path
import re
import sqlite3
import unittest

MAIN = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def read(path): return (MAIN / path).read_text()

class InventoryIndexContract(unittest.TestCase):
    def test_sql_schema_duplicate_ids_and_scope_cascade(self):
        index = read("mods/LocalInventoryIndex.kt")
        ddl = re.findall(r'db\.execSQL\((?:"""(CREATE.*?)"""|"(CREATE[^"]+)")\)', index, re.S)
        self.assertEqual(len(ddl), 8)
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.execute("PRAGMA foreign_keys=ON")
        for triple, single in ddl:
            db.execute(triple or single)
        db.executemany("INSERT INTO scopes VALUES(?,?,?,?)", [("direct",0,0,1),("root",0,0,1)])
        def insert(scope, path, instance):
            db.execute("""INSERT INTO mods(scope,path,instance,uid,name,author,version,enabled,manifest,installed_at,bytes)
                         VALUES(?,?,?,?,?,?,?,?,?,?,?)""",(scope,path,instance,"duplicate.id","name","author","1",1,"{}",0,0))
            db.execute("INSERT INTO edges VALUES(?,?,?,?,?,?)",(scope,path,0,"host","1",1))
        insert("direct","A","instance1")
        insert("direct","B","instance2")
        insert("root","A","instance1")
        self.assertEqual(db.execute("SELECT COUNT(*) FROM mods WHERE scope='direct' AND uid='duplicate.id'").fetchone()[0],2)
        with self.assertRaises(sqlite3.IntegrityError):
            insert("direct","C","instance1")
        db.execute("DELETE FROM mods WHERE scope='direct' AND path='A'")
        self.assertEqual(db.execute("SELECT COUNT(*) FROM edges WHERE scope='direct'").fetchone()[0],1)
        db.execute("DELETE FROM scopes WHERE scope='direct'")
        self.assertEqual(db.execute("SELECT COUNT(*) FROM mods").fetchone()[0],1)
        self.assertEqual(db.execute("SELECT COUNT(*) FROM edges").fetchone()[0],1)
        self.assertIn("edges_reverse",{row[1] for row in db.execute("PRAGMA index_list(edges)")})

    def test_warm_scope_is_not_confirmed_write_input(self):
        fm = read("mods/ModFileManager.kt")
        warm = fm.split("fun warmDisplayInventory()",1)[1].split("fun verifiedInventoryScope",1)[0]
        self.assertIn("backend?.let(::bindingFor)",warm)
        self.assertIn("readIndex(binding)",warm)
        self.assertNotIn("displaySnapshot = DisplaySnapshot",warm)
        self.assertNotIn("_inventoryChanges.value =",warm)
        preview = fm.split("fun previewMembership(",1)[1].split("private fun commitLoadout",1)[0]
        self.assertIn("bindingFor(backend) == displayBinding",preview)
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        self.assertIn("fileManager.warmDisplayInventory()",vm)
        self.assertIn("applyInstalledResults(warm.mods, complete = true, warm = warm)",vm)
        self.assertIn("state.inventoryReconciling",vm)
        self.assertIn("warm.scope == fileManager.verifiedInventoryScope()",vm)

    def test_direct_scoped_metadata_and_mutation_deltas_are_bounded(self):
        direct = read("mods/DirectInventoryObservation.kt")
        self.assertIn("cached.evidence == before",direct)
        self.assertIn("!force && (!scoped || !directlyDirty)",direct)
        self.assertIn("scopes.flatMap(::boundaries)",direct)
        self.assertIn("unchanged + rows",direct)
        tree = read("mods/ModTreePaths.kt")
        self.assertIn("knownLeaf(dir)",tree)
        self.assertIn("val folder = resolve(root, subtree)",tree)
        fm = read("mods/ModFileManager.kt")
        self.assertIn("publishInventoryChange(emptyList(), removed = setOf(review.folder)",fm)
        self.assertIn("renames = fresh.preview.steps.associate",fm)
        self.assertIn("provider = plan.backend.id",fm)
        self.assertIn("parseMod(safeFolder(it.targetName), withSize = false)",fm)
        self.assertIn("requestInventoryIndexRebuild()",fm)
        index = read("mods/LocalInventoryIndex.kt")
        self.assertIn("context.noBackupFilesDir",index)
        self.assertIn("val changed = next.values.filter",index)
        self.assertIn("db.beginTransaction()",index)
        self.assertIn("actualGeneration == (prior?.generation ?: 0L)",index)
        self.assertIn("db.setTransactionSuccessful()",index)
        self.assertIn("MAX_INDEX_BYTES",index)
        self.assertIn("MAX_WATCHES = 256",read("mods/LocalInventoryWatcher.kt"))
        self.assertIn("mod.localInstanceId?.let",read("ui/screens/LocalModInlineRow.kt"))

    def test_external_profile_reconcile_is_compare_and_set(self):
        store = read("mods/ModDataStore.kt")
        body = store.split("fun reconcileExternalInventory",1)[1].split("suspend fun saveProfile",1)[0]
        self.assertIn("expected.pending || expected.deployment != null || !expected.seeded",body)
        self.assertIn("current.pending",body)
        self.assertIn("current.activeId != expected.activeId",body)
        self.assertIn("!= prior",body)
        self.assertIn("if (it.id == prior.id)",body)
        policy = read("mods/LocalInventoryIndex.kt")
        self.assertIn("if (previous.size > 1) continue",policy)

if __name__ == "__main__": unittest.main()
