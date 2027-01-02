package com.sdvsync.fileaccess

import com.sdvsync.mods.*
import java.io.*
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.*
import java.util.Locale
import java.util.UUID

/** Fixed-version, bounded binary framing shared by the app, Binder and app_process.
 * A frame contains relative paths only. No absolute path is accepted as a source. */
internal object ArchiveWire {
    const val MAGIC = 0x43424135
    const val MAX_ENTRIES = 250_000
    const val MAX_UPLOAD = 1_073_741_824L
    const val MAX_EXPORT = 4_294_967_296L
    const val MAX_WIRE = MAX_EXPORT + 536_870_912L
    const val MAX_MANIFESTS = ModTreePaths.MAX_MOD_FOLDERS
    const val MAX_MANIFEST_BYTES = 32 * 1024 * 1024
    fun validId(id: String) = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
    fun hash(value: String) = value.also { require(Regex("[0-9a-f]{64}").matches(it)) }
    fun path(value: String) = value.also { require(ModTreePaths.valid(it)) }
    class Budget(private val maxBytes: Long, private val maxEntry: Long = maxBytes) {
        private var bytes = 0L
        private var entries = 0
        fun add(length: Long) {
            require(length in 0..maxEntry && length <= maxBytes - bytes && ++entries <= MAX_ENTRIES) { "Archive transfer exceeds limits" }
            bytes += length
        }
    }
    data class Node(val path: String, val directory: Boolean)
    data class ManifestRow(val path: String, val valid: Boolean, val text: String, val hasConfig: Boolean? = null)
    fun writeEvidence(output: DataOutputStream, evidence: InventoryEvidence) {
        for (field in listOf(evidence.manifestKey, evidence.manifestTime, evidence.directoryKey, evidence.directoryTime)) {
            require(field.length <= 512)
            output.writeUTF(field)
        }
        require(evidence.size in 0..262144)
        output.writeLong(evidence.size)
    }
    fun readEvidence(input: DataInputStream): InventoryEvidence {
        fun field() = input.readUTF().also { require(it.length <= 512) }
        val key = field(); val time = field(); val directory = field(); val directoryTime = field()
        val size = input.readLong().also { require(it in 0..262144) }
        return InventoryEvidence(key, time, size, directory, directoryTime)
    }
    data class Target(val exists: Boolean, val nodes: List<Node>) {
        val files get() = nodes.filterNot { it.directory }.map { it.path }.toSet()
        fun validateMerge(source: File) {
            val old = nodes.associateBy { it.path.lowercase(Locale.ROOT) }
            for (node in ArchiveWire.nodes(source)) old[node.path.lowercase(Locale.ROOT)]?.let {
                require(it == node) { "Merge has a case or file/folder conflict; choose clean replacement" }
            }
        }
    }
    fun nodes(root: File): List<Node> {
        require(Files.isDirectory(root.toPath(), NOFOLLOW_LINKS))
        val result = mutableListOf<Node>()
        fun walk(dir: File, prefix: String) {
            val seen = mutableSetOf<String>()
            for (child in requireNotNull(dir.listFiles()).sortedBy { it.name }) {
                val name = path(if (prefix.isEmpty()) child.name else "$prefix/${child.name}")
                require(seen.add(child.name.lowercase(Locale.ROOT)) && result.size < MAX_ENTRIES)
                val isDir = Files.isDirectory(child.toPath(), NOFOLLOW_LINKS)
                require(isDir || Files.isRegularFile(child.toPath(), NOFOLLOW_LINKS)) { "Unsafe archive tree entry" }
                result += Node(name, isDir)
                if (isDir) walk(child, name)
            }
        }
        walk(root, "")
        return result
    }
    private fun copyExact(input: InputStream, output: OutputStream, size: Long) {
        val buffer = ByteArray(64 * 1024)
        var left = size
        while (left > 0) {
            val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            require(n > 0) { "Truncated archive transfer" }
            output.write(buffer, 0, n)
            left -= n
        }
    }
    fun writeTree(out: DataOutputStream, root: File, budget: Budget) {
        val items = nodes(root)
        out.writeInt(items.size)
        for (node in items) {
            val file = File(root, node.path)
            val size = if (node.directory) 0L else Files.size(file.toPath())
            budget.add(size)
            out.writeUTF(node.path); out.writeBoolean(node.directory); out.writeLong(size)
            if (!node.directory) Files.newInputStream(file.toPath(), READ, NOFOLLOW_LINKS).use {
                copyExact(it, out, size); require(it.read() == -1) { "Source changed during transfer" }
            }
        }
    }
    fun readTree(input: DataInputStream, root: File, budget: Budget, durable: Boolean = false) {
        check(root.mkdir()) { "Archive transfer destination occupied" }
        val count = input.readInt().also { require(it in 0..MAX_ENTRIES) }
        val seen = mutableSetOf<String>()
        val directories = mutableSetOf("")
        for (i in 0 until count) {
            val name = path(input.readUTF()); require(seen.add(name.lowercase(Locale.ROOT)))
            val dir = input.readBoolean(); val size = input.readLong()
            require(!dir || size == 0L); budget.add(size)
            val file = File(root, name)
            require(name.substringBeforeLast('/', "") in directories) { "Missing or case-mismatched parent" }
            require(file.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()) &&
                Files.isDirectory(file.parentFile!!.toPath(), NOFOLLOW_LINKS))
            if (dir) { check(file.mkdir()); directories.add(name) }
            else if (durable) java.nio.channels.FileChannel.open(file.toPath(), CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
                copyExact(input, java.nio.channels.Channels.newOutputStream(channel), size)
                channel.force(true)
            } else Files.newOutputStream(file.toPath(), CREATE_NEW, WRITE, NOFOLLOW_LINKS).use {
                copyExact(input, it, size)
            }
        }
    }
    fun writeRoot(out: DataOutputStream, root: BatchRoot) { out.writeUTF(root.canonicalPath); out.writeUTF(root.key) }
    fun readRoot(input: DataInputStream) = BatchRoot(input.readUTF(), input.readUTF().also { require(it.isNotBlank() && it.length <= 1024) })
    fun writePlan(out: DataOutputStream, plan: BatchPhysicalPlan) {
        out.writeUTF(plan.id); writeRoot(out, plan.root); out.writeInt(plan.steps.size)
        for (step in plan.steps) { out.writeUTF(step.name); out.writeBoolean(step.hadOriginal); out.writeUTF(step.oldHash); out.writeUTF(step.newHash) }
    }
    fun readPlan(input: DataInputStream): BatchPhysicalPlan {
        val id = input.readUTF().also { require(validId(it)) }; val root = readRoot(input)
        val count = input.readInt().also { require(it in 1..256) }
        val steps = List(count) {
            val name = path(input.readUTF()); val had = input.readBoolean(); val old = input.readUTF()
            if (had) hash(old) else require(old.isEmpty())
            val new = input.readUTF()
            if (new == "REMOVE") require(had) else hash(new)
            BatchStep(name, had, old, new)
        }
        require(ModTreePaths.disjoint(steps.map { it.name }))
        return BatchPhysicalPlan(id, root, steps)
    }
    fun writeText(out: DataOutputStream, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8); require(bytes.size <= 262144)
        out.writeInt(bytes.size); out.write(bytes)
    }
    fun readText(input: DataInputStream): String {
        val bytes = ByteArray(input.readInt().also { require(it in 0..262144) }); input.readFully(bytes)
        return bytes.toString(Charsets.UTF_8).also { require('\uFFFD' !in it && '\u0000' !in it) }
    }
    fun requireEnd(input: DataInputStream) { require(input.read() == -1) { "Unexpected archive transfer bytes" } }
}
