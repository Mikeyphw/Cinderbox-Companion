package com.sdvsync.fileaccess

import com.sdvsync.BuildConfig
import com.sdvsync.local.PlatformStoragePaths
import com.sdvsync.mods.*
import java.io.*
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.Locale

/** Only the Cinderbox Mods root and generated reserved staging directories are accessible.
 * The application retains the journal and owns the snapshot storage. */
internal object PrivilegedArchiveWorker {
    fun execute(rawInput: InputStream, rawOutput: OutputStream) {
        require(!BuildConfig.CBNX_LAB && android.os.Process.myUid() in setOf(0, 2000))
        val input = DataInputStream(rawInput.buffered())
        val output = DataOutputStream(rawOutput.buffered())
        require(input.readInt() == ArchiveWire.MAGIC)
        val op = input.readUTF()
        val root = PrivilegedLocalRead.target("MODS", "")
        require(PlatformStoragePaths.inspect(root).safe && Files.isDirectory(root.toPath(), NOFOLLOW_LINKS))
        val engine = DirectBatchPhysicalBackend(root, ArchiveWire.MAX_EXPORT)
        val identity = engine.reviewIdentity()
        output.writeInt(ArchiveWire.MAGIC)
        when (op) {
            "identity" -> { ArchiveWire.requireEnd(input); ArchiveWire.writeRoot(output, identity) }
            "inventory", "display-inventory" -> {
                ArchiveWire.requireEnd(input)
                val categories = if (op == "display-inventory") linkedSetOf<String>() else null
                val rows = ModTreePaths.reviewManifests(root, observedCategories = categories)
                require(rows.size <= ArchiveWire.MAX_MANIFESTS)
                var bytes = 0L
                output.writeInt(rows.size)
                for (row in rows) {
                    val path = row.file.relativeTo(root).invariantSeparatorsPath
                    require(path.length <= 2048)
                    val text = readManifest(row.file)
                    bytes += text.toByteArray(Charsets.UTF_8).size
                    require(bytes <= ArchiveWire.MAX_MANIFEST_BYTES)
                    output.writeUTF(path); output.writeBoolean(row.validLayout); ArchiveWire.writeText(output, text)
                    output.writeByte(if (!row.validLayout) -1 else when (ModConfigBytes.present(row.file.parentFile!!)) { true -> 1; false -> 0; null -> -1 })
                }
                if (categories != null) {
                    require(categories.size <= 250000)
                    output.writeInt(categories.size)
                    categories.forEach { output.writeUTF(it) }
                }
            }
            "reconcile-display" -> {
                val force = input.readBoolean()
                val prior = mutableMapOf<String, InventoryEvidence>()
                repeat(input.readInt().also { require(it in 0..ArchiveWire.MAX_MANIFESTS) }) {
                    val path = ArchiveWire.path(input.readUTF())
                    require(prior.put(path, ArchiveWire.readEvidence(input)) == null)
                }
                val audits = List(input.readInt().also { require(it in 0..InventoryReconcilePolicy.AUDIT_BATCH) }) {
                    ArchiveWire.path(input.readUTF())
                }.toSet()
                ArchiveWire.requireEnd(input)
                val categories = linkedSetOf<String>()
                val rows = ModTreePaths.reviewManifests(root, observedCategories = categories).filter { it.validLayout }
                require(rows.size <= ArchiveWire.MAX_MANIFESTS)
                var bytes = 0L
                output.writeInt(rows.size)
                for (row in rows) {
                    val folder = requireNotNull(row.file.parentFile)
                    val path = ModTreePaths.relative(root, folder)
                    val evidence = DirectInventoryObservation.evidence(row.file)
                    bytes += evidence.size
                    require(bytes <= ArchiveWire.MAX_MANIFEST_BYTES)
                    val reuse = !force && path !in audits && evidence.reusable && prior[path] == evidence
                    output.writeUTF(path)
                    ArchiveWire.writeEvidence(output, evidence)
                    output.writeLong(row.file.lastModified())
                    output.writeByte(when (ModConfigBytes.present(folder)) { true -> 1; false -> 0; null -> -1 })
                    output.writeBoolean(!reuse)
                    if (!reuse) ArchiveWire.writeText(output, readManifest(row.file))
                    check(DirectInventoryObservation.evidence(row.file) == evidence) { "Manifest changed during observation" }
                }
                require(engine.reviewIdentity() == identity) { "Mods root changed during observation" }
                output.writeInt(categories.size.also { require(it <= 250000) })
                categories.forEach { output.writeUTF(it) }
            }
            "category" -> {
                val path = input.readUTF(); ArchiveWire.requireEnd(input)
                output.writeUTF(ModTreePaths.category(root, path))
            }
            "inspect" -> {
                val name = ArchiveWire.path(input.readUTF()); ArchiveWire.requireEnd(input)
                val target = ModTreePaths.resolve(root, name)
                val present = physicalExists(target)
                output.writeBoolean(present)
                if (present) {
                    val nodes = modNodes(target)
                    output.writeInt(nodes.size)
                    for (node in nodes) { output.writeUTF(node.path); output.writeBoolean(node.directory) }
                }
            }
            "fingerprint" -> {
                val names = List(input.readInt().also { require(it in 1..256) }) { ArchiveWire.path(input.readUTF()) }
                require(ModTreePaths.disjoint(names)); ArchiveWire.requireEnd(input)
                output.writeUTF(engine.destinationFingerprint(names))
            }
            "prepare", "prepare-restore" -> PrivilegedModFolderWorker.withMutationLock(root) {
                prepare(input, output, root, engine, identity, op == "prepare-restore")
            }
            "export-snapshot" -> PrivilegedModFolderWorker.withMutationLock(root) {
                PrivilegedModFolderWorker.requireGameNotRunning()
                require(ArchiveWire.readRoot(input) == identity)
                val name = ArchiveWire.path(input.readUTF())
                val digest = ArchiveWire.hash(input.readUTF())
                ArchiveWire.requireEnd(input)
                val target = ModTreePaths.resolve(root, name)
                modNodes(target)
                require(ModManifestParser().parse(readManifest(File(target, "manifest.json"))) != null)
                engine.exportSnapshot(name, digest) { source ->
                    output.writeUTF(source.expectedHash)
                    ArchiveWire.writeTree(output, source.files, ArchiveWire.Budget(ArchiveWire.MAX_EXPORT))
                }
                output.writeBoolean(true)
            }
            "read-config" -> {
                val name = ArchiveWire.path(input.readUTF())
                val uid = input.readUTF(); val version = input.readUTF()
                ArchiveWire.requireEnd(input)
                val target = ModTreePaths.resolve(root, name)
                val manifest = requireNotNull(ModManifestParser().parse(readManifest(File(target, "manifest.json"))))
                require(manifest.uniqueID.equals(uid, true) && manifest.version == version)
                val bytes = ModConfigBytes.read(target)
                output.writeBoolean(bytes != null)
                if (bytes != null) { output.writeInt(bytes.size); output.write(bytes) }
            }
            "prepare-remove" -> PrivilegedModFolderWorker.withMutationLock(root) {
                val id = input.readUTF().also { require(ArchiveWire.validId(it)) }
                require(ArchiveWire.readRoot(input) == identity)
                val expected = ArchiveWire.hash(input.readUTF())
                val name = ArchiveWire.path(input.readUTF())
                ArchiveWire.requireEnd(input)
                val target = ModTreePaths.resolve(root, name)
                modNodes(target)
                require(ModManifestParser().parse(readManifest(File(target, "manifest.json"))) != null)
                val plan = engine.prepareRemoval(id, name, { source ->
                    output.writeInt(0)
                    ArchiveWire.writeTree(output, source.files, ArchiveWire.Budget(ArchiveWire.MAX_EXPORT))
                }, expected)
                output.writeInt(-1); ArchiveWire.writePlan(output, plan)
            }
            "commit", "rollback", "cleanup" -> {
                val plan = ArchiveWire.readPlan(input); ArchiveWire.requireEnd(input)
                require(plan.root == identity)
                PrivilegedModFolderWorker.withMutationLock(root) {
                    require(engine.rootIdentity() == plan.root)
                    when (op) {
                        "commit" -> {
                            // Staged payload must still contain a single exact mod identity.
                            for (i in plan.steps.indices) {
                                if (plan.steps[i].removal) modNodes(ModTreePaths.resolve(root, plan.steps[i].name))
                                else modNodes(File(root, ".m9-batch-${plan.id}/incoming/$i"))
                            }
                            engine.commit(plan) { PrivilegedModFolderWorker.requireGameNotRunning() }
                        }
                        "rollback" -> check(engine.rollback(plan)) { "Archive rollback unresolved" }
                        else -> engine.cleanup(plan)
                    }
                    output.writeBoolean(true)
                }
            }
            else -> error("Unknown archive transaction operation")
        }
        output.flush()
    }

    private fun physicalExists(file: File): Boolean {
        if (Files.exists(file.toPath(), NOFOLLOW_LINKS)) return true
        check(Files.notExists(file.toPath(), NOFOLLOW_LINKS)) { "Cannot establish destination state" }
        return false
    }
    private fun readManifest(file: File): String {
        require(Files.isRegularFile(file.toPath(), NOFOLLOW_LINKS) && file.length() in 0..262144L)
        return Files.newInputStream(file.toPath(), java.nio.file.StandardOpenOption.READ, NOFOLLOW_LINKS).use { stream ->
            val bytes = ByteArray(262145); var count = 0
            while (count < bytes.size) {
                val n = stream.read(bytes, count, bytes.size - count)
                if (n < 0) break
                require(n > 0); count += n
            }
            require(count <= 262144)
            bytes.copyOf(count).toString(Charsets.UTF_8).also { require('\uFFFD' !in it && '\u0000' !in it) }
        }
    }
    private fun modNodes(folder: File): List<ArchiveWire.Node> {
        require(PlatformStoragePaths.inspect(folder).safe)
        val nodes = ArchiveWire.nodes(folder)
        require(nodes.count { it.path.substringAfterLast('/').equals("manifest.json", true) } == 1 &&
            nodes.any { it.path == "manifest.json" && !it.directory }) { "Not an unambiguous mod folder" }
        return nodes
    }
    private fun prepare(input: DataInputStream, output: DataOutputStream, root: File,
                        engine: DirectBatchPhysicalBackend, identity: BatchRoot, exact: Boolean = false) {
        val id = input.readUTF().also { require(ArchiveWire.validId(it)) }
        require(ArchiveWire.readRoot(input) == identity)
        val expected = ArchiveWire.hash(input.readUTF())
        val count = input.readInt().also { require(it in 1..256 && (!exact || it == 1)) }
        val upload = File(root, ".m9-batch-transfer-$id")
        check(upload.mkdir()) { "Archive transfer already exists" }
        try {
            val budget = if (exact) ArchiveWire.Budget(ArchiveWire.MAX_EXPORT) else ArchiveWire.Budget(ArchiveWire.MAX_UPLOAD, 128L * 1024 * 1024)
            val entries = List(count) { i ->
                val name = ArchiveWire.path(input.readUTF())
                val mode = ModReplacementMode.valueOf(input.readUTF())
                val exactHash = if (exact) ArchiveWire.hash(input.readUTF()) else null
                require(!exact || mode == ModReplacementMode.CLEAN_REPLACE)
                val source = File(upload, i.toString())
                ArchiveWire.readTree(input, source, budget); modNodes(source)
                BatchModEntry(name, source, mode, exactHash)
            }
            ArchiveWire.requireEnd(input)
            require(ModTreePaths.disjoint(entries.map { it.targetName }))
            // Revalidate archive identities against the manifest-only installed inventory.
            // Never replace a category or unrelated mod even if a request has a valid path.
            val parser = ModManifestParser()
            var manifestBytes = 0L
            val installed = ModTreePaths.reviewManifests(root).also { require(it.size <= ArchiveWire.MAX_MANIFESTS) }
                .map { row ->
                    val text = readManifest(row.file)
                    manifestBytes += text.toByteArray(Charsets.UTF_8).size
                    require(manifestBytes <= ArchiveWire.MAX_MANIFEST_BYTES)
                    Triple(row.file.parentFile.relativeTo(root).invariantSeparatorsPath, row.validLayout, text)
                }.groupBy { parser.readUniqueId(it.third)?.lowercase(Locale.ROOT) }
            val ids = mutableSetOf<String>()
            for (entry in entries) {
                val manifest = requireNotNull(parser.parse(readManifest(File(entry.sourceFolder, "manifest.json"))))
                val uid = manifest.uniqueID.lowercase(Locale.ROOT); require(ids.add(uid))
                val matches = installed[uid].orEmpty()
                require(matches.size <= 1 && matches.all { it.second && it.first == entry.targetName && parser.parse(it.third) != null })
                val target = ModTreePaths.resolve(root, entry.targetName)
                if (physicalExists(target)) {
                    require(matches.size == 1); modNodes(target)
                } else require(matches.isEmpty())
            }
            PrivilegedModFolderWorker.requireGameNotRunning()
            val exportBudget = ArchiveWire.Budget(ArchiveWire.MAX_EXPORT)
            val plan = engine.prepare(id, entries, snapshot = { source ->
                output.writeInt(entries.indexOfFirst { it.targetName == source.name }.also { require(it >= 0) })
                ArchiveWire.writeTree(output, source.files, exportBudget)
            }, expectedExistingDigest = expected)
            output.writeInt(-1); ArchiveWire.writePlan(output, plan)
        } finally {
            // Only the generated upload workspace is cleaned; engine workspace remains
            // until journal-backed commit/rollback/cleanup. No live mod is deleted here.
            if (PlatformStoragePaths.inspect(upload).safe && upload.canonicalFile.parentFile == root.canonicalFile)
                runCatching { ArchiveWire.nodes(upload); upload.deleteRecursively() }
        }
    }
}
