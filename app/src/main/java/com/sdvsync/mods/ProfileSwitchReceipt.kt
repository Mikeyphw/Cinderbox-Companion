package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModProfile
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.Properties

data class ProfileSwitchReceipt(val oldIds: Set<String>, val before: String, val after: String,
                                val label: String, val createdAt: Long) {
    fun status(mods: List<InstalledMod>): String = when (ModCompatibility.fingerprint(mods)) {
        after -> if (before == after) "NO_CHANGE" else "UNDO_AVAILABLE"
        before -> "ORIGINAL_LOADOUT"
        else -> "INVENTORY_CHANGED"
    }
    fun rollbackProfile() = ModProfile("Previous loadout", oldIds)
}

/** One retained latest switch witness, published before the existing rename journal runs. */
internal class ProfileSwitchStore(private val privateRoot: File, private val modsRoot: File) {
    private val maxReceiptBytes = 4L * 1024 * 1024
    private val file get() = File(privateRoot, "profile-switch-v1.properties")
    fun read(): ProfileSwitchReceipt? {
        if (!Files.exists(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        check(Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS) && file.length() in 1..maxReceiptBytes)
        val p = Properties().apply { file.inputStream().use { load(it) } }
        require(p.getProperty("schema") == "1" && p.getProperty("mods_root") == modsRoot.canonicalPath) { "Switch witness belongs to a different Mods root" }
        val count = p.getProperty("count").toInt()
        require(count >= 0 && count == p.size - 7)
        val ids = (0 until count).map { p.getProperty("id.$it") }.toSet()
        require(ids.size == count && ids.all(AdvancedLoadoutPolicy::validId))
        val before = p.getProperty("before"); val after = p.getProperty("after")
        require(listOf(before,after).all { it.matches(Regex("[a-f0-9]{64}")) })
        require(p.stringPropertyNames() == setOf("schema","mods_root","count","before","after","label","created") +
            (0 until count).map { "id.$it" })
        return ProfileSwitchReceipt(ids, before, after, p.getProperty("label"), p.getProperty("created").toLong())
    }
    fun prepare(mods: List<InstalledMod>, plan: LoadoutPlan): ProfileSwitchReceipt {
        val ids = mods.filter { it.enabled }.map { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }.toSet()
        require(ids.all(AdvancedLoadoutPolicy::validId))
        // Refuse corrupted receipt instead of silently overwriting it.
        read()
        val receipt = ProfileSwitchReceipt(ids, plan.preview.fingerprint,
            AdvancedLoadoutPolicy.afterFingerprint(mods, plan.preview), plan.target.name, System.currentTimeMillis())
        val props = Properties().apply {
            setProperty("schema", "1"); setProperty("mods_root", modsRoot.canonicalPath); setProperty("count", ids.size.toString())
            setProperty("before", receipt.before); setProperty("after", receipt.after)
            setProperty("label", receipt.label); setProperty("created", receipt.createdAt.toString())
            ids.sorted().forEachIndexed { i, id -> setProperty("id.$i", id) }
        }
        check(privateRoot.isDirectory || privateRoot.mkdirs())
        val temp = File.createTempFile(".profile-switch-", ".tmp", privateRoot)
        try {
            FileOutputStream(temp).use { output -> props.store(output, null); output.fd.sync() }
            check(temp.length() in 1..maxReceiptBytes) { "Profile switch receipt exceeds byte limit" }
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temp.delete() }
        return receipt
    }
}
