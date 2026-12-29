package com.sdvsync.mods.profile

import com.sdvsync.mods.models.ModProfile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import com.sdvsync.fileaccess.PrivilegedModFolderWorker
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

/** Disposable Android fixtures; no Steam, mods root, private user data or file mutations. */
@RunWith(AndroidJUnit4::class)
class M25PortableProfileDeviceTest {
    @Test fun metadataRoundtripAndNoPaths() {
        val item = ModProfile("Test farm", setOf("Author.Example"),
            notes = mapOf("Author.Example" to "Personal notes"))
        val portable = PortableProfileCodec.export(item)
        val text = String(portable, Charsets.UTF_8)
        assertFalse(text.contains("/storage/emulated"))
        assertFalse(text.contains("nexus_api_key"))
        val decoded = PortableProfileCodec.import(ByteArrayInputStream(portable))
        assertEquals(item.id, decoded.id)
        assertEquals(decoded, PortableProfileCodec.import(ByteArrayInputStream(
            ("/* profile metadata */\n" + text + "\n// end").toByteArray(Charsets.UTF_8))))
        assertEquals(setOf("author.example"), decoded.enabledModIds)
        assertEquals("Personal notes", decoded.notes["author.example"])

        // Exercise a real Android JSON round trip well above the former 512-ID
        // limit, including an export larger than the old 256 KiB byte ceiling.
        val ids = (0 until 3500).map { "example.${it}." + "x".repeat(90) }.toSet()
        val large = ModProfile("Large farm", ids)
        val encoded = PortableProfileCodec.export(large)
        assertTrue(encoded.size > 262144)
        assertEquals(large, PortableProfileCodec.import(ByteArrayInputStream(encoded)))
        assertEquals(listOf(large), PortableProfileCodec.decodeStored(PortableProfileCodec.encodeStored(listOf(large))))

        // No privileged action: qualify the exact framed request decoder and
        // JSON move/hash rows with a payload larger than the old Binder budget.
        val moves = JSONArray()
        val hashes = JSONArray()
        repeat(1500) { i ->
            val path = "Category/Mod-${i}-" + "x".repeat(100)
            moves.put(JSONArray().put(path).put(path.substringBeforeLast('/') + "/." + path.substringAfterLast('/')))
            hashes.put("a".repeat(64))
        }
        val request = JSONObject().put("moves", moves).put("hashes", hashes).toString().toByteArray(Charsets.UTF_8)
        assertTrue(request.size > PrivilegedModFolderWorker.LEGACY_MAX_REQUEST)
        val frame = ByteArrayOutputStream().also { bytes ->
            DataOutputStream(bytes).use { it.writeInt(request.size); it.write(request) }
        }.toByteArray()
        val decodedRequest = PrivilegedModFolderWorker.readFramedRequest(DataInputStream(ByteArrayInputStream(frame)))
        assertArrayEquals(request, decodedRequest)
        val plan = JSONObject(String(decodedRequest, Charsets.UTF_8))
        assertEquals(1500, PrivilegedModFolderWorker.moves(plan).size)
        assertEquals(1500, PrivilegedModFolderWorker.hashes(plan).size)
        assertTrue(runCatching { PrivilegedModFolderWorker.readFramedRequest(
            DataInputStream(ByteArrayInputStream(frame + byteArrayOf(0)))) }.isFailure)
        assertTrue(runCatching { PrivilegedModFolderWorker.readFramedRequest(
            DataInputStream(ByteArrayInputStream(frame.copyOf(frame.size - 1)))) }.isFailure)
    }

    @Test fun legacyMigrationIsStableAcrossLoadsAndStoreWrites() {
        val old = """[{"name":"Farm","enabledModIds":["My.Mod"],"createdAt":2}]"""
        val profile = PortableProfileCodec.decodeStored(old).single()
        assertEquals(profile, PortableProfileCodec.decodeStored("// legacy\n" + old).single())
        assertEquals(profile.id, PortableProfileCodec.decodeStored(old).single().id)
        assertEquals(profile.id, PortableProfileCodec.decodeStored(
            PortableProfileCodec.encodeStored(listOf(profile))).single().id)
    }

    @Test fun rejectsDuplicateIdsAndUnexpectedSchema() {
        val json = JSONObject(String(PortableProfileCodec.export(
            ModProfile("Farm", setOf("A.Mod"))), Charsets.UTF_8))
        json.getJSONObject("profile").put("enabledModIds",
            JSONArray().put("A.Mod").put("a.mod"))
        assertTrue(runCatching { PortableProfileCodec.import(
            ByteArrayInputStream(json.toString().toByteArray(Charsets.UTF_8))) }.isFailure)
        val altered = JSONObject(String(PortableProfileCodec.export(
            ModProfile("Farm", setOf("A.Mod"))), Charsets.UTF_8))
        altered.put("schema_version", 4)
        assertTrue(runCatching { PortableProfileCodec.import(
            ByteArrayInputStream(altered.toString().toByteArray(Charsets.UTF_8))) }.isFailure)
    }

    @Test fun rejectsInvalidUtf8OversizeAndCorruptLegacyWithoutMutatingBytes() {
        assertTrue(runCatching { PortableProfileCodec.import(
            ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28))) }.isFailure)
        assertTrue(runCatching { PortableProfileCodec.import(ByteArrayInputStream(
            ByteArray(PortableProfileCodec.MAX_PORTABLE_BYTES + 1) { 0x20.toByte() })) }.isFailure)
        val corrupt = "[{broken json"
        assertTrue(runCatching { PortableProfileCodec.decodeStored(corrupt) }.isFailure)
        assertEquals("[{broken json", corrupt)
    }
}
