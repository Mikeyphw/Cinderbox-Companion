package com.sdvsync.mods

import android.database.sqlite.SQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.sdvsync.mods.models.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class LocalInventoryIndexDeviceTest {
    @Test fun sqliteRoundTripScopedDeltaEdgesAndRootSeparation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "cb-ux03-test-${UUID.randomUUID()}.db"
        val scope = InventoryBinding("fixture","/fixture/Mods","root-1","DIRECT","")
        val other = scope.copy(provider="ROOT")
        val manifest = ModManifest("Pack","Fixture","1.2","same","Example",contentPackFor=ContentPackFor("host","1"),
            dependencies=listOf(ModDependency("optional",isRequired=false)),updateKeys=listOf("Nexus:123"))
        fun row(path:String) = InventoryRecord(InstalledMod(manifest,path,File(scope.root,path).absolutePath,true,hasConfig=true))
        try {
            val initial = InventoryIndexPolicy.reconcile(null,scope,listOf(row("A"),row("B")))
            var first = initial
            LocalInventoryIndex(context,name).use { db ->
                val written = db.write(null,initial)
                assertEquals(2,written.changedRows)
                first = initial.copy(generation=written.generation)
                assertEquals(first,db.read(scope,ModManifestParser()))
                assertNull(db.read(other,ModManifestParser()))
                assertEquals(0,db.write(first,first).changedRows)
                val next = InventoryIndexPolicy.reconcile(first,scope,listOf(row("B"),row(".A").let {
                    it.copy(mod=it.mod.copy(enabled=false))
                }),mapOf("A" to ".A"))
                val delta = db.write(first,next) // one removal + one insertion
                assertEquals(2,delta.changedRows)
                val committed = next.copy(generation=delta.generation)
                assertEquals(committed,db.read(scope,ModManifestParser()))
                assertTrue(runCatching { db.write(first,first) }.isFailure) // stale writer CAS
                db.readableDatabase.rawQuery("SELECT COUNT(*) FROM edges WHERE scope=?",arrayOf(scope.key)).use {
                    assertTrue(it.moveToFirst()); assertEquals(4,it.getInt(0))
                }
                val second = InventoryIndexPolicy.reconcile(null,other,listOf(row("C")))
                db.write(null,second)
                assertEquals(committed,db.read(scope,ModManifestParser()))
            }
            LocalInventoryIndex(context,name).use { reopened ->
                val rows = reopened.read(scope,ModManifestParser())!!.mods
                assertEquals(setOf(".A","B"),rows.map { it.folderName }.toSet())
                assertEquals(first.mods.single { it.folderName=="A" }.localInstanceId,rows.single { it.folderName==".A" }.localInstanceId)
                reopened.forget(scope)
                assertNull(reopened.read(scope,ModManifestParser()))
                assertNotNull(reopened.read(other,ModManifestParser()))
            }
        } finally { SQLiteDatabase.deleteDatabase(File(context.noBackupFilesDir,name)) }
    }
    @Test fun categoryOnlyGenerationAndAdditiveV1MigrationPreserveInstanceIds() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "cb-ux05-test-${UUID.randomUUID()}.db"
        val scope = InventoryBinding("fixture","/fixture/Mods","root-1","DIRECT","")
        val row = InventoryRecord(InstalledMod(ModManifest("Mod","Fixture","1","mod.id",""),
            "Parent/Mod", "/fixture/Mods/Parent/Mod", true))
        try {
            val initial = InventoryIndexPolicy.reconcile(null, scope, listOf(row))
            val first = LocalInventoryIndex(context,name).use { db ->
                val written = db.write(null, initial)
                db.writableDatabase.execSQL("DROP TABLE categories")
                db.writableDatabase.version = 1
                initial.copy(generation = written.generation)
            }
            LocalInventoryIndex(context,name).use { db ->
                val migrated = requireNotNull(db.read(scope,ModManifestParser()))
                assertEquals(first.mods.single().localInstanceId, migrated.mods.single().localInstanceId)
                assertEquals(setOf("Parent"), migrated.categories)
                val next = InventoryIndexPolicy.reconcile(migrated, scope, migrated.records,
                    categories = setOf("Parent","Empty","Empty/Nested"))
                val written = db.write(migrated,next)
                assertEquals(0,written.changedRows)
                assertTrue(written.generation > migrated.generation)
                assertEquals(next.categories, db.read(scope,ModManifestParser())!!.categories)
                assertTrue(runCatching { db.write(migrated,migrated) }.isFailure)
            }
        } finally { SQLiteDatabase.deleteDatabase(File(context.noBackupFilesDir,name)) }
    }
}
