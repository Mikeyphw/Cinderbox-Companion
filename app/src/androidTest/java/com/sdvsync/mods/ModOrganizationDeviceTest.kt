package com.sdvsync.mods

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Cache-only filesystem fixture with independent private transaction evidence. */
@RunWith(AndroidJUnit4::class)
class ModOrganizationDeviceTest {
    @Test fun reviewedMoveUndoAndStaleReview() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(base.cacheDir.toPath(), "mod10-organization-").toFile()
        try {
            val context = object : ContextWrapper(base) {
                override fun getFilesDir(): File = File(root, "private").apply { mkdirs() }
            }
            val mods = File(root, "Mods").apply { mkdir() }
            val source = File(mods, "Frameworks/.Alpha").apply { mkdirs() }
            File(mods, "Packs").mkdir()
            File(source, "manifest.json").writeText("""{"Name":"Alpha","Author":"Fixture","Version":"1.0.0","UniqueID":"Fixture.Alpha"}""")
            File(source, "config.json").writeText("original")
            val manager = ModFileManager(context, ModManifestParser(), mods)
            val request = OrganizationRequest(OrganizationAction.MOVE, setOf("Fixture.Alpha"), destinationCategory = "Packs")
            val stale = manager.previewOrganization(request)
            File(source, "config.json").appendText(" edit")
            assertTrue(runCatching { manager.commitOrganizationFixture(stale) }.isFailure)
            assertTrue(source.isDirectory)
            val reviewed = manager.previewOrganization(request)
            assertTrue(runCatching { manager.commitOrganization(reviewed, true, GameSessionObservation.UNKNOWN) }.isFailure)
            assertEquals(1, manager.commitOrganizationFixture(reviewed))
            val target = File(mods, "Packs/.Alpha")
            assertEquals("original edit", File(target, "config.json").readText())
            assertFalse(source.exists())
            val reopened = ModFileManager(context, ModManifestParser(), mods)
            val undo = reopened.previewOrganization(OrganizationRequest(OrganizationAction.UNDO))
            assertEquals(1, reopened.commitOrganizationFixture(undo))
            assertEquals("original edit", File(source, "config.json").readText())
            assertFalse(target.exists())
        } finally { root.deleteRecursively() }
    }
}
