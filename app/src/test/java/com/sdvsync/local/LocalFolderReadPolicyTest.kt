package com.sdvsync.local

import com.sdvsync.mods.models.ModManifest
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalFolderReadPolicyTest {
    @get:Rule val temp = TemporaryFolder()
    private val mods = LocalFolderReadPolicy.Destination.MODS
    private val game = LocalFolderReadPolicy.Destination.GAME_FILES
    private fun parse(text: String): ModManifest? =
        text.takeIf { it == "valid" }?.let { ModManifest("Example", "Author", "1.0", "Author.Example", "") }

    @Test fun exactIndependentTrees() {
        val authority = "com.android.externalstorage.documents"
        val base = "primary:StardewValley/desktop/"
        assertTrue(LocalFolderReadPolicy.matchesTree(mods, authority, base + "Mods"))
        assertTrue(LocalFolderReadPolicy.matchesTree(game, authority, base + "GameFiles"))
        for (bad in listOf("Mods/child", "Mods-elsewhere", "Saves", "GameFiles", "Mods/../Mods"))
            assertFalse(LocalFolderReadPolicy.matchesTree(mods, authority, base + bad))
        assertFalse(LocalFolderReadPolicy.matchesTree(mods, "foreign", base + "Mods"))
    }

    @Test fun missingRequiresObservableParentAndEmptyDirectoryIsReadable() {
        val dir = File(temp.root, "Mods")
        assertEquals(LocalFolderState.MISSING, LocalFolderReadPolicy.state(dir))
        assertEquals(LocalFolderState.UNAVAILABLE, LocalFolderReadPolicy.state(File(dir, "nested")))
        assertTrue(dir.mkdir())
        assertEquals(LocalFolderState.READABLE, LocalFolderReadPolicy.state(dir))
        val alias = File(temp.root, "MODS")
        if (!alias.exists()) assertEquals(LocalFolderState.UNAVAILABLE, LocalFolderReadPolicy.state(alias))
        assertEquals(LocalFolderState.UNSAFE, LocalFolderReadPolicy.state(File(temp.root, "file").apply { writeText("x") }))
        val link = File(temp.root, "link")
        Files.createSymbolicLink(link.toPath(), dir.toPath())
        assertEquals(LocalFolderState.UNSAFE, LocalFolderReadPolicy.state(link))
    }

    @Test fun partialInventoryDoesNotDiscardReadableMods() {
        val reader = object : LocalFolderPreview.Reader {
            override fun children(relative: String) = when (relative) {
                "" -> listOf(LocalFolderPreview.Child("Category", true), LocalFolderPreview.Child("Blocked", true),
                    LocalFolderPreview.Child("Link", true, false))
                "Category" -> listOf(LocalFolderPreview.Child("Example", true))
                "Category/Example" -> listOf(LocalFolderPreview.Child("manifest.json", false))
                else -> null
            }
            override fun open(relative: String) = ByteArrayInputStream("valid".toByteArray())
        }
        val result = LocalFolderPreview.inspect(reader, mods, ::parse)
        assertTrue(result.readable)
        assertTrue(result.incomplete)
        assertEquals("Category/Example", result.mods.single().folder)
    }

    @Test fun failedListingNotEmptyAndGameNeverReadsFiles() {
        val unavailable = object : LocalFolderPreview.Reader {
            override fun children(relative: String): List<LocalFolderPreview.Child>? = null
            override fun open(relative: String) = error("Must not open")
        }
        assertFalse(LocalFolderPreview.inspect(unavailable, mods, ::parse).readable)
        val empty = object : LocalFolderPreview.Reader {
            override fun children(relative: String) = emptyList<LocalFolderPreview.Child>()
            override fun open(relative: String) = error("Must not open")
        }
        val result = LocalFolderPreview.inspect(empty, game, ::parse)
        assertTrue(result.readable)
        assertFalse(result.incomplete)
        assertEquals(0, result.visibleEntries)
    }

    @Test fun oversizedManifestAndAmbiguousNamesAreNotUsable() {
        val reader = object : LocalFolderPreview.Reader {
            override fun children(relative: String) = when (relative) {
                "" -> listOf(LocalFolderPreview.Child("A", true), LocalFolderPreview.Child("a", true),
                    LocalFolderPreview.Child("B", true))
                "B" -> listOf(LocalFolderPreview.Child("manifest.json", false))
                else -> error("Ambiguous entry was followed")
            }
            override fun open(relative: String) = ByteArrayInputStream(ByteArray(262145))
        }
        val result = LocalFolderPreview.inspect(reader, mods, ::parse)
        assertTrue(result.incomplete)
        assertTrue(result.mods.isEmpty())
    }
}
