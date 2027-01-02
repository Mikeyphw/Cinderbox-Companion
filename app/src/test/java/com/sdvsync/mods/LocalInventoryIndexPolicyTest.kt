package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModManifest
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class LocalInventoryIndexPolicyTest {
    private fun binding(root: String = "/mods", provider: String = "DIRECT") =
        InventoryBinding("fixture",root,"key",provider,"")
    private fun record(id: String, path: String, enabled: Boolean = true, key: String = path) =
        InventoryRecord(InstalledMod(ModManifest(id,"Fixture","1",id,""),path,"/mods/$path",enabled),
            InventoryEvidence("manifest-$key","1",1,key,"1"))

    @Test fun duplicateIdsHaveStableDistinctPhysicalIdentitiesAndKnownRenameKeepsIdentity() {
        val scope = binding()
        val first = InventoryIndexPolicy.reconcile(null,scope,listOf(record("same","A"),record("same","B")))
        val a = first.mods.single { it.folderName == "A" }.localInstanceId
        val b = first.mods.single { it.folderName == "B" }.localInstanceId
        assertNotEquals(a,b)
        val next = InventoryIndexPolicy.reconcile(first,scope,listOf(record("same",".A",false,"A"),record("same","B")),mapOf("A" to ".A"))
        assertEquals(a,next.mods.single { it.folderName == ".A" }.localInstanceId)
        assertEquals(b,next.mods.single { it.folderName == "B" }.localInstanceId)
        val other = InventoryIndexPolicy.reconcile(first,binding(provider="ROOT"),listOf(record("same","A")))
        assertNotEquals(a,other.mods.single().localInstanceId)
    }

    @Test fun externalRenameUsesUniqueDirectoryIdentityAndReplacementDoesNot() {
        val scope = binding()
        val first = InventoryIndexPolicy.reconcile(null,scope,listOf(record("x","A",key="inode1")))
        val moved = InventoryIndexPolicy.reconcile(first,scope,listOf(record("x","B",key="inode1")))
        assertEquals(first.mods.single().localInstanceId,moved.mods.single().localInstanceId)
        val replaced = InventoryIndexPolicy.reconcile(moved,scope,listOf(record("x","B",key="inode2")))
        assertNotEquals(moved.mods.single().localInstanceId,replaced.mods.single().localInstanceId)
    }

    @Test fun externalMembershipRetainsMissingAndSkipsAmbiguity() {
        val before = listOf(record("removed","Gone").mod,record("toggle","Toggle").mod,
            record("duplicate","D1").mod,record("duplicate","D2").mod,record("unchanged","U",false).mod)
        val after = listOf(record("toggle",".Toggle",false).mod,record("duplicate","D1",false).mod,
            record("unchanged","U",false).mod,record("new","New").mod)
        assertEquals(setOf("removed","duplicate","unchanged","missing","new"),
            InventoryIndexPolicy.externalMembership(before,after,setOf("removed","toggle","duplicate","unchanged","missing")))
    }

    @Test fun largeFixtureRetainsAllUnchangedIdentities() {
        val scope = binding()
        val rows = (0 until 523).map { record("mod.$it","Folder$it") }
        val first = InventoryIndexPolicy.reconcile(null,scope,rows)
        val next = InventoryIndexPolicy.reconcile(first,scope,rows.map {
            if (it.mod.folderName == "Folder17") it.copy(mod=it.mod.copy(folderName=".Folder17",folderPath="/mods/.Folder17",enabled=false)) else it
        },mapOf("Folder17" to ".Folder17"))
        assertEquals(first.mods.associate { it.manifest.uniqueID to it.localInstanceId },
            next.mods.associate { it.manifest.uniqueID to it.localInstanceId })
        assertEquals(1,next.mods.count { !it.enabled })
    }

    @Test fun directObservationReadsOnlyDirtySubtreeAndExplicitRefreshVerifiesPreservedTimestamp() {
        val root = Files.createTempDirectory("cb-ux03-observation").toFile()
        try {
            fun leaf(path:String, text:String): File = File(root,path).apply { mkdirs() }.let {
                File(it,"manifest.json").apply { writeText(text) }
            }
            val changed = leaf("Cat/Pack","1")
            leaf("Other","1")
            fun parse(text: String) = ModManifest("Mod$text","Fixture",text,"id.$text","")
            val scope = binding(root.canonicalPath)
            val first = DirectInventoryObservation.observe(root,null,true,parse=::parse)
            assertEquals(2,first.manifestsRead)
            val image = InventoryIndexPolicy.reconcile(null,scope,first.records)
            val warm = DirectInventoryObservation.observe(root,image,false,parse=::parse)
            if (image.records.all { it.evidence?.reusable == true }) {
                assertEquals(0,warm.manifestsRead)
                assertEquals(2,warm.reused)
            }
            val timestamp = Files.getLastModifiedTime(changed.toPath())
            changed.writeText("2")
            Files.setLastModifiedTime(changed.toPath(),timestamp)
            val scoped = DirectInventoryObservation.observe(root,image,false,setOf("Cat/Pack/manifest.json"),parse=::parse)
            assertEquals(1,scoped.manifestsRead)
            assertEquals("2",scoped.records.single { it.mod.folderName == "Cat/Pack" }.mod.manifest.version)
            assertEquals("1",scoped.records.single { it.mod.folderName == "Other" }.mod.manifest.version)
            val verified = DirectInventoryObservation.observe(root,image,true,parse=::parse)
            assertEquals(2,verified.manifestsRead)
            assertEquals("2",verified.records.single { it.mod.folderName == "Cat/Pack" }.mod.manifest.version)
            changed.parentFile!!.deleteRecursively()
            val removed = DirectInventoryObservation.observe(root,image,false,setOf("Cat/Pack"),parse=::parse)
            assertEquals(listOf("Other"),removed.records.map { it.mod.folderName })
            assertEquals(0,removed.manifestsRead)
        } finally { root.deleteRecursively() }
    }
    @Test fun directCategoryObservationCapturesEmptyFoldersButNeverModAssets() {
        val root = Files.createTempDirectory("cb-ux05-categories").toFile()
        try {
            File(root,"Parent/Empty/Nested").mkdirs()
            val mod = File(root,"Parent/Mod").apply { mkdirs() }
            File(mod,"manifest.json").writeText("1")
            File(mod,"assets/Nested").mkdirs()
            fun parse(text: String) = ModManifest("Fixture","Author",text,"mod.id","")
            val scope = binding(root.canonicalPath)
            val first = DirectInventoryObservation.observe(root,null,true,parse=::parse)
            assertEquals(setOf("Parent","Parent/Empty","Parent/Empty/Nested"),first.categories)
            val image = InventoryIndexPolicy.reconcile(null,scope,first.records,categories=first.categories)
            File(root,"Parent/Empty/Nested").delete()
            val scoped = DirectInventoryObservation.observe(root,image,false,setOf("Parent/Empty/Nested"),parse=::parse)
            assertEquals(setOf("Parent","Parent/Empty"),scoped.categories)
            assertEquals(0,scoped.manifestsRead)
            assertEquals(first.records.map { it.mod.folderName },scoped.records.map { it.mod.folderName })
        } finally { root.deleteRecursively() }
    }
}
