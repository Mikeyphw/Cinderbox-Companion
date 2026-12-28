package com.sdvsync.mods

import com.sdvsync.local.PlatformStoragePaths
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModProfile
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.Properties
import java.util.UUID

data class ProfileConfigItem(val uniqueId: String, val version: String, val digest: String, val bytes: Int)
data class ProfileConfigBackup(val id: String, val profileId: String, val label: String,
                               val createdAt: Long, val items: List<ProfileConfigItem>)
data class ProfileConfigReview(val snapshotId: String, val profileId: String, val item: ProfileConfigItem,
                               val folder: String, val currentDigest: String?,
                               val provider: String? = null, val storageBinding: String? = null,
                               val existingDigest: String? = null)

/** Private immutable root config.json backups only. Never portable profile content. */
internal class ProfileConfigVault(private val privateRoot: File, private val modsRoot: File) {
    companion object {
        private const val MAX_FILES = 128
        private const val MAX_FILE = 1024 * 1024
        private const val MAX_TOTAL = 16 * 1024 * 1024
        private const val MAX_BACKUPS = 16
        private val noFollow = LinkOption.NOFOLLOW_LINKS
    }
    private val root get() = File(privateRoot, "profile-configs-v1")
    private fun uuid(value: String): Boolean = runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)
    private fun exists(file: File) = Files.exists(file.toPath(), noFollow)
    private fun regular(file: File) = Files.isRegularFile(file.toPath(), noFollow)
    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun checkRoot() {
        check(PlatformStoragePaths.inspect(root).safe && (!exists(root) || Files.isDirectory(root.toPath(), noFollow)))
    }
    private fun directory(id: String): File {
        require(uuid(id)); checkRoot()
        return File(root, id).also { check(Files.isDirectory(it.toPath(), noFollow)) }
    }
    private fun readBytes(file: File, max: Int = MAX_FILE): ByteArray {
        check(PlatformStoragePaths.inspect(file).safe && regular(file)) { "Config is not a safe regular file" }
        val before = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, noFollow)
        check(before.size() in 0..max.toLong()) { "Config exceeds backup limit" }
        val bytes = Files.newInputStream(file.toPath(), StandardOpenOption.READ, noFollow).use { stream ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val n = stream.read(buffer, 0, minOf(buffer.size, max + 1 - out.size()))
                if (n < 0) break
                check(n > 0); out.write(buffer, 0, n); check(out.size() <= max)
            }
            out.toByteArray()
        }
        val after = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, noFollow)
        check(bytes.size.toLong() == before.size() && before.size() == after.size() &&
            before.lastModifiedTime() == after.lastModifiedTime() && before.fileKey() == after.fileKey()) { "Config changed while reading" }
        return bytes
    }
    private fun config(mod: InstalledMod): File {
        val folder = ModTreePaths.resolve(modsRoot, mod.folderName)
        check(folder.isDirectory)
        val matches = requireNotNull(folder.listFiles()).filter { it.name.equals("config.json", true) }
        check(matches.size <= 1 && (matches.isEmpty() || matches.single().name == "config.json")) { "Ambiguous config filename" }
        return File(folder, "config.json").also {
            check(PlatformStoragePaths.inspect(it).safe && (!exists(it) || regular(it))) { "Unsafe config destination" }
        }
    }
    private fun metadata(dir: File): ProfileConfigBackup {
        val meta = File(dir, "index.properties")
        val p = Properties().apply { readBytes(meta, 256 * 1024).inputStream().use { load(it) } }
        require(p.getProperty("schema") == "1" && uuid(dir.name) && uuid(p.getProperty("profile")))
        val count = p.getProperty("count").toInt()
        require(count in 1..MAX_FILES)
        val entries = (0 until count).map { i ->
            val id = p.getProperty("id.$i"); val version = p.getProperty("version.$i")
            val hash = p.getProperty("sha.$i"); val bytes = p.getProperty("bytes.$i").toInt()
            require(AdvancedLoadoutPolicy.validId(id) && version.length in 1..128 && version.none(Char::isISOControl) &&
                hash.matches(Regex("[a-f0-9]{64}")) && bytes in 0..MAX_FILE)
            check(regular(File(dir, "$i.bin")) && File(dir, "$i.bin").length() == bytes.toLong())
            ProfileConfigItem(id, version, hash, bytes)
        }
        require(entries.map { it.uniqueId }.distinct().size == entries.size && entries.sumOf { it.bytes } <= MAX_TOTAL)
        require(p.stringPropertyNames() == setOf("schema", "profile", "label", "created", "count") +
            (0 until count).flatMap { i -> listOf("id.$i","version.$i","sha.$i","bytes.$i") })
        return ProfileConfigBackup(dir.name, p.getProperty("profile"), p.getProperty("label"), p.getProperty("created").toLong(), entries)
    }
    fun list(): List<ProfileConfigBackup> {
        checkRoot()
        if (!exists(root)) return emptyList()
        val all = requireNotNull(root.listFiles())
        check(all.size <= MAX_BACKUPS * 3) { "Config vault contains too many retained or interrupted entries" }
        val dirs = all.filter { uuid(it.name) }
        require(dirs.size <= MAX_BACKUPS)
        return dirs.map { metadata(directory(it.name)) }.sortedByDescending { it.createdAt }
    }
    private fun publish(profileId: String, label: String, contents: List<Pair<ProfileConfigItem, ByteArray>>): ProfileConfigBackup {
        require(uuid(profileId) && label.length in 1..160 && label.none(Char::isISOControl))
        require(contents.size in 1..MAX_FILES && contents.sumOf { it.second.size } <= MAX_TOTAL)
        require(list().size < MAX_BACKUPS) { "Config backup limit reached; remove an old backup first" }
        check(root.isDirectory || root.mkdirs())
        checkRoot()
        val id = UUID.randomUUID().toString()
        val stage = Files.createTempDirectory(root.toPath(), ".stage-").toFile()
        try {
            val props = Properties().apply {
                setProperty("schema","1"); setProperty("profile",profileId); setProperty("label",label)
                setProperty("created",System.currentTimeMillis().toString()); setProperty("count",contents.size.toString())
            }
            contents.forEachIndexed { i, (item, bytes) ->
                require(item.digest == sha(bytes) && item.bytes == bytes.size && AdvancedLoadoutPolicy.validId(item.uniqueId))
                FileOutputStream(File(stage, "$i.bin")).use { out -> out.write(bytes); out.fd.sync() }
                props.setProperty("id.$i",item.uniqueId); props.setProperty("version.$i",item.version)
                props.setProperty("sha.$i",item.digest); props.setProperty("bytes.$i",item.bytes.toString())
            }
            FileOutputStream(File(stage,"index.properties")).use { out -> props.store(out, null); out.fd.sync() }
            Files.move(stage.toPath(), File(root,id).toPath(), StandardCopyOption.ATOMIC_MOVE)
            return metadata(directory(id))
        } finally {
            if (exists(stage)) { stage.listFiles()?.forEach { it.delete() }; stage.delete() }
        }
    }
    fun capture(profile: ModProfile, mods: List<InstalledMod>): ProfileConfigBackup =
        captureWith(profile, mods) { mod -> ModConfigBytes.read(config(mod).parentFile!!) }

    fun captureWith(profile: ModProfile, mods: List<InstalledMod>, read: (InstalledMod) -> ByteArray?): ProfileConfigBackup {
        val ids = AdvancedLoadoutPolicy.ids(profile)
        require(ids.size <= 512)
        val groups = mods.groupBy { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }
        val items = mutableListOf<Pair<ProfileConfigItem, ByteArray>>()
        var total = 0
        for (id in ids.sorted()) {
            val mod = requireNotNull(groups[id]?.singleOrNull()) { "Profile contains a missing or duplicate mod: $id" }
            val bytes = read(mod) ?: continue
            check(items.size < MAX_FILES && bytes.size <= minOf(MAX_FILE, MAX_TOTAL - total)) { "Config backup limit exceeded" }
            total += bytes.size
            val version = mod.manifest.version
            require(version.length in 1..128 && version.none(Char::isISOControl))
            items += ProfileConfigItem(id,version,sha(bytes),bytes.size) to bytes
        }
        require(items.isNotEmpty()) { "No existing root config.json files in this profile" }
        return publish(profile.id, profile.name, items)
    }
    fun preview(snapshotId: String, uid: String, mods: List<InstalledMod>): ProfileConfigReview =
        previewWith(snapshotId, uid, mods) { mod -> ModConfigBytes.read(config(mod).parentFile!!) }

    fun previewWith(snapshotId: String, uid: String, mods: List<InstalledMod>, read: (InstalledMod) -> ByteArray?): ProfileConfigReview {
        val dir = directory(snapshotId); val backup = metadata(dir)
        val item = backup.items.single { it.uniqueId == uid }
        val index = backup.items.indexOf(item)
        check(sha(readBytes(File(dir,"$index.bin"))) == item.digest) { "Backup content checksum changed" }
        val mod = mods.single { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) == uid }
        check(mod.manifest.version == item.version) { "Backup belongs to a different installed version" }
        val digest = read(mod)?.let(::sha)
        return ProfileConfigReview(snapshotId, backup.profileId, item, mod.folderName, digest)
    }
    fun reviewedBytes(review: ProfileConfigReview): ByteArray {
        val dir = directory(review.snapshotId)
        val backup = metadata(dir)
        require(backup.profileId == review.profileId && review.item in backup.items)
        return readBytes(File(dir, "${backup.items.indexOf(review.item)}.bin")).also {
            check(sha(it) == review.item.digest) { "Config backup changed" }
        }
    }

    fun retainBeforeRestore(review: ProfileConfigReview, bytes: ByteArray?) {
        check(bytes?.let(::sha) == review.currentDigest) { "Current config changed" }
        if (bytes != null) publish(review.profileId, "Before config restore",
            listOf(review.item.copy(digest = sha(bytes), bytes = bytes.size) to bytes))
    }

    /** One explicitly approved file, with a separate retained preimage before replacement. */
    fun restore(review: ProfileConfigReview, mods: List<InstalledMod>) {
        check(preview(review.snapshotId, review.item.uniqueId, mods) == review) { "Config changed; review again" }
        val mod = mods.single { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) == review.item.uniqueId }
        val dest = config(mod)
        val dir = directory(review.snapshotId)
        val backup = metadata(dir)
        val bytes = readBytes(File(dir,"${backup.items.indexOf(review.item)}.bin"))
        check(sha(bytes) == review.item.digest)
        if (review.currentDigest == review.item.digest) return
        if (review.currentDigest != null) {
            val original = readBytes(dest)
            check(sha(original) == review.currentDigest)
            publish(review.profileId, "Before config restore", listOf(review.item.copy(digest = sha(original), bytes = original.size) to original))
        }
        val stage = Files.createTempFile(dest.parentFile!!.toPath(), ".cbmod14-config-", ".tmp").toFile()
        try {
            FileOutputStream(stage).use { out -> out.write(bytes); out.fd.sync() }
            check(preview(review.snapshotId, review.item.uniqueId, mods) == review) { "Config changed during review" }
            check(config(mod) == dest)
            // No fallback to non-atomic replacement on unsupported storage.
            Files.move(stage.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            check(sha(readBytes(dest)) == review.item.digest) { "Config restore could not be verified; inspect retained backup" }
        } finally { stage.delete() }
    }
    /** Explicitly discard a known private snapshot only; no recursion or mod path involved. */
    fun remove(id: String) {
        val dir = directory(id); val backup = metadata(dir)
        val expected = (backup.items.indices.map { "$it.bin" } + "index.properties").toSet()
        val children = requireNotNull(dir.listFiles())
        check(children.map { it.name }.toSet() == expected && children.all(::regular))
        // Rename out of the published index before unlinking immutable private files.
        val trash = File(root, ".discard-${UUID.randomUUID()}")
        Files.move(dir.toPath(), trash.toPath(), StandardCopyOption.ATOMIC_MOVE)
        val moved = requireNotNull(trash.listFiles())
        check(moved.map { it.name }.toSet() == expected && moved.all(::regular))
        moved.forEach { check(it.delete()) }; check(trash.delete())
    }
}
