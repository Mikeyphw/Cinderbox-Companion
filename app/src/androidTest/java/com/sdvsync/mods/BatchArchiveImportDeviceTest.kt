package com.sdvsync.mods

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class BatchArchiveImportDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { out ->
            entries.forEach { (path, content) ->
                out.putNextEntry(ZipEntry(path)); out.write(content); out.closeEntry()
            }
        }
    }.toByteArray()
    private fun manifest(id: String) =
        """{"Name":"Fixture","Author":"Test","Version":"1.0.0","UniqueID":"$id","UpdateKeys":["Nexus:123"]}"""
    private fun payload(id: String) = zip("Pack/manifest.json" to manifest(id).toByteArray(),
        "Pack/config.json" to "{}".toByteArray())

    @Test fun zipWithNoOptionalMetadataImportsAllMods() {
        val work = Files.createTempDirectory(context.cacheDir.toPath(),"batch-test-").toFile()
        try {
            val input = File(work,"input.zip").apply { writeBytes(zip(
                "First.zip" to payload("Test.First"), "Second.zip" to payload("Test.Second"))) }
            val progress = mutableListOf<Pair<Int,Int>>()
            val result = BatchArchiveImport.normalize(context,input,work) { done,total -> progress += done to total }
            assertTrue(result.isBatch)
            assertEquals(2,result.count)
            assertEquals(0,result.catalogCount)
            assertEquals(listOf(1 to 2,2 to 2),progress)
            ZipFile(result.archive).use { archive ->
                val folders = archive.entries().asSequence().filter { it.name.endsWith("/manifest.json") }
                    .map { it.name.substringBeforeLast('/').substringAfterLast('/') }.toSet()
                assertEquals(2,folders.size)
                val ids = archive.entries().asSequence().filter { it.name.endsWith("/manifest.json") }.map {
                    ModManifestParser().parse(archive.getInputStream(it).bufferedReader().use { r -> r.readText() })!!.uniqueID
                }.toSet()
                assertEquals(setOf("Test.First","Test.Second"),ids)
            }
        } finally { work.deleteRecursively() }
    }

    @Test fun metadataIsInertAndAlternateFilesBecomeSeparateReviews() {
        val work = Files.createTempDirectory(context.cacheDir.toPath(),"batch-test-").toFile()
        val id = "Fixture.${UUID.randomUUID()}"
        try {
            val input = File(work,"input.zip").apply { writeBytes(zip("First.zip" to payload(id),
                "cinderbox-batch.json" to """{"app":"Cinderbox Companion Batch","v":1,"mods":[{"game":"stardewvalley","modId":"123","name":"Offline","files":[{"fileId":"456","savedAs":"First.zip"}]}]}""".toByteArray())) }
            val result = BatchArchiveImport.normalize(context,input,work) { _,_ -> }
            assertEquals(1,result.count)
            assertEquals("Offline",OfflineBatchCatalog(context).read(ModManifestParser().parse(manifest(id))!!)!!.name)
            input.writeBytes(zip("First.zip" to payload(id),"Second.zip" to zip(
                "Pack/manifest.json" to manifest(id).toByteArray(), "Pack/config.json" to "{\"variant\":true}".toByteArray())))
            val alternatives = BatchArchiveImport.normalize(context,input,work) { _,_ -> }
            assertEquals(2, alternatives.parts.size)
            assertTrue(alternatives.parts.all { it.count == 1 })
            input.writeBytes(zip("Invalid.zip" to zip(
                "A/manifest.json" to manifest(id).toByteArray(),
                "B/manifest.json" to manifest(id).replace("1.0.0", "2.0.0").toByteArray())))
            assertTrue(runCatching { BatchArchiveImport.normalize(context,input,work) { _,_ -> } }.isFailure)
        } finally { work.deleteRecursively() }
    }
    @Test fun combinedEntryBudgetCreatesMultipleReviewParts() {
        val work = Files.createTempDirectory(context.cacheDir.toPath(),"batch-test-").toFile()
        try {
            fun large(id: String) = zip(*((listOf("Pack/manifest.json" to manifest(id).toByteArray()) +
                (0 until 1500).map { "Pack/assets/$it.txt" to byteArrayOf(1) }).toTypedArray()))
            val input = File(work,"input.zip").apply { writeBytes(zip(
                "First.zip" to large("Test.LargeA"), "Second.zip" to large("Test.LargeB"))) }
            val result = BatchArchiveImport.normalize(context,input,work) { _,_ -> }
            assertEquals(2,result.parts.size)
            result.parts.forEach { part -> ZipFile(part.archive).use { archive ->
                assertTrue(archive.size() <= 3000)
            } }
        } finally { work.deleteRecursively() }
    }

    @Test fun duplicatePayloadsAcrossSourcesAndNestedMixedArchives() {
        val work = Files.createTempDirectory(context.cacheDir.toPath(), "batch-dedup-").toFile()
        try {
            val input = File(work, "input.zip").apply {
                writeBytes(zip("A/manifest.json" to manifest("Test.A").toByteArray(),
                    "A/asset.zip" to payload("Test.AssetNotAMod"),
                    "wrapper.zip" to zip("inner.zip" to payload("Test.B")),
                    "duplicate.zip" to payload("Test.B")))
            }
            val result = BatchArchiveImport.normalize(context, input, work) { _, _ -> }
            assertEquals(2, result.count)
            assertEquals(1, result.duplicates)
            val ids = ZipFile(result.archive).use { archive ->
                archive.entries().asSequence().filter { it.name.endsWith("/manifest.json") }.map {
                    ModManifestParser().parse(archive.getInputStream(it).bufferedReader().use { r -> r.readText() })!!.uniqueID
                }.toSet()
            }
            assertEquals(setOf("Test.A", "Test.B"), ids)
            input.writeBytes(payload("Test.B"))
            val repeated = BatchArchiveImport.normalize(context, input, work,
                previousPayloads = result.payloads) { _, _ -> }
            assertTrue(repeated.parts.isEmpty())
            assertEquals(1, repeated.duplicates)
        } finally { work.deleteRecursively() }
    }

}
