package com.sdvsync.mods

import android.content.Context
import android.graphics.BitmapFactory
import com.sdvsync.mods.models.ModManifest
import com.sdvsync.util.ZipBudget
import org.json.JSONObject
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import com.github.junrar.Archive
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Browser exports are transport containers, not install authority. No HTML is executed.
 * Normalize each part into a regular multi-mod ZIP for the existing atomic installer. */
internal object BatchArchiveImport {
    const val MAX_ARCHIVE = 1_073_741_824L
    const val MAX_CONTAINER = 4L * MAX_ARCHIVE + 64L * 1024 * 1024
    private const val MAX_EXPANDED = 8L * MAX_ARCHIVE
    private const val MAX_REVIEW_PARTS = 24
    private const val PART_PAYLOAD_BYTES = MAX_ARCHIVE - 16L * 1024 * 1024
    private const val MAX_CATALOG = 4L * 1024 * 1024
    private const val MAX_IMAGE = 2L * 1024 * 1024
    private const val MAX_FILES = 3000
    private val extensions = setOf("zip", "7z", "rar")
    private val idPattern = Regex("[1-9][0-9]{0,11}")
    data class Part(val archive: File, val count: Int)
    data class Result(val parts: List<Part>, val count: Int, val catalogCount: Int, val isBatch: Boolean,
        val payloads: Set<String> = emptySet(), val duplicates: Int = 0) {
        val archive: File get() = parts.single().archive
    }
    data class CatalogRow(val modId: String, val fileId: String, val name: String, val author: String,
        val summary: String, val description: String, val category: String, val picture: String?)
    fun isArchive(name: String) = name.substringAfterLast('.', "").lowercase(Locale.ROOT) in extensions
    fun safePath(name: String): String {
        val path = name.removeSuffix("/")
        require(path.length in 1..2048 && path.split('/').size <= 48 &&
            path.split('/').all { it.isNotEmpty() && it != "." && it != ".." &&
                it.none { c -> c == '\\' || c == ':' || c.isISOControl() } }) { "Unsafe archive member" }
        return path
    }
    private fun bounded(input: InputStream, output: OutputStream, limit: Long, checkActive: () -> Unit = {}): Long {
        var total = 0L
        val buffer = ByteArray(64 * 1024)
        while (true) {
            checkActive()
            val n = input.read(buffer)
            if (n < 0) break
            total += n
            require(total <= limit) { "Archive byte limit exceeded" }
            output.write(buffer, 0, n)
        }
        return total
    }
    private fun catalog(text: String, html: Boolean): Map<String, CatalogRow> {
        val json = if (!html) text else {
            val match = Regex("""(?is)<script\s+type=["']application/json["']\s+id=["']nbd-catalog["']\s*>(.*?)</script\s*>""")
                .find(text) ?: return emptyMap()
            match.groupValues[1]
        }
        val obj = JSONObject(json)
        require(obj.optInt("v") == 1 && obj.optString("app") in setOf("Nexus Batch Download", "Cinderbox Companion Batch"))
        val mods = obj.getJSONArray("mods")
        require(mods.length() <= 500)
        val rows = linkedMapOf<String, CatalogRow>()
        fun plain(value: String, cap: Int) = value.filterNot(Char::isISOControl).take(cap)
        for (i in 0 until mods.length()) {
            val mod = mods.getJSONObject(i)
            if (!mod.optString("game").equals("stardewvalley", true)) continue
            val modId = mod.optString("modId")
            if (!idPattern.matches(modId)) continue
            val files = mod.optJSONArray("files") ?: continue
            require(files.length() <= 500)
            val picture = mod.optJSONArray("pictures")?.optString(0)?.takeIf { it.isNotBlank() }
                ?.let { runCatching { safePath(it) }.getOrNull() }
            for (j in 0 until files.length()) {
                val file = files.getJSONObject(j)
                val fileId = file.optString("fileId")
                if (!idPattern.matches(fileId)) continue
                val path = safePath(file.getString("savedAs"))
                require(rows.size < 500 && rows.put(path, CatalogRow(modId,fileId,
                    plain(mod.optString("name"), 200), plain(mod.optString("author"), 200),
                    plain(mod.optString("summary"), 1000), plain(mod.optString("text"), 8000),
                    plain(mod.optString("category"), 100), picture)) == null) { "Ambiguous catalog archive path" }
            }
        }
        return rows
    }
    private fun entries(zip: ZipFile): List<ZipEntry> {
        val seen = hashSetOf<String>()
        require(zip.size() <= 12_000) { "Container entry limit exceeded" }
        val list = zip.entries().asSequence().toList()
        require(list.size <= 12_000) { "Container entry limit exceeded" }
        list.forEach { require(seen.add(safePath(it.name).lowercase(Locale.ROOT))) { "Ambiguous archive entry" } }
        return list.filterNot { it.isDirectory }
    }

    // All nested inputs are copied into private staging; no extraction to shared storage.
    private fun extract(input: File, dest: File, budget: ZipBudget, checkActive: () -> Unit) {
        val seen = hashSetOf<String>()
        fun member(name: String, directory: Boolean, stream: InputStream?) {
            checkActive()
            budget.nextEntry()
            val path = safePath(name)
            require(seen.add(path.lowercase(Locale.ROOT))) { "Ambiguous nested ZIP member" }
            val target = File(dest, path)
            require(target.canonicalPath.startsWith(dest.canonicalPath + File.separator))
            if (directory) require(target.isDirectory || target.mkdirs())
            else {
                require(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
                require(!target.exists())
                target.outputStream().buffered().use { budget.copyEntry(object : java.io.FilterInputStream(requireNotNull(stream)) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        checkActive()
                        return super.read(b, off, len)
                    }
                    override fun read(): Int { checkActive(); return super.read() }
                }, it) }
            }
        }
        when (input.extension.lowercase(Locale.ROOT)) {
            "zip" -> ZipFile(input).use { zip ->
                entries(zip).forEach { entry -> zip.getInputStream(entry).use { member(entry.name, false, it) } }
            }
            "7z" -> SevenZFile.builder().setFile(input).setMaxMemoryLimitKb(128 * 1024).get().use { seven ->
                while (true) {
                    val entry = seven.nextEntry ?: break
                    require(!entry.isAntiItem) { "Unsupported 7z entry" }
                    val stream = object : InputStream() {
                        override fun read(): Int = seven.read()
                        override fun read(b: ByteArray, off: Int, len: Int): Int = seven.read(b, off, len)
                    }
                    member(entry.name, entry.isDirectory, stream)
                }
            }
            "rar" -> Archive(input).use { archive ->
                require(!archive.isEncrypted && !archive.isPasswordProtected) { "Encrypted RAR is unsupported" }
                for (header in archive.fileHeaders) {
                    checkActive()
                    require(!header.isEncrypted && !header.isSplitBefore && !header.isSplitAfter &&
                        header.redirection == null) { "Linked, encrypted or multi-volume RAR entry is unsupported" }
                    val path = safePath(header.fileName.replace('\\','/'))
                    budget.nextEntry()
                    require(seen.add(path.lowercase(Locale.ROOT)))
                    val target = File(dest,path)
                    require(target.canonicalPath.startsWith(dest.canonicalPath + File.separator))
                    if (header.isDirectory) { require(target.isDirectory || target.mkdirs()); continue }
                    require(header.unpSize in 0..128L * 1024 * 1024)
                    require(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
                    require(!target.exists())
                    target.outputStream().buffered().use { raw ->
                        var bytes = 0L
                        fun account(count: Int) {
                            checkActive()
                            bytes += count
                            require(bytes <= 128L * 1024 * 1024) { "RAR entry limit exceeded" }
                            budget.accountBytes(count.toLong())
                        }
                        archive.extractFile(header,object : OutputStream() {
                            override fun write(b: Int) { account(1); raw.write(b) }
                            override fun write(b: ByteArray,off: Int,len: Int) { account(len); raw.write(b,off,len) }
                        })
                    }
                }
            }
            else -> error("Unsupported archive format")
        }
    }

    /** Ignore provider MIME/name claims; detect ZIP, 7z and RAR signatures. */
    fun detectFormat(file: File): File {
        val signature = ByteArray(8)
        val count = file.inputStream().use { it.read(signature) }
        fun starts(vararg values: Int) = count >= values.size && values.indices.all { signature[it].toInt() and 255 == values[it] }
        val extension = when {
            starts(0x50,0x4b,0x03,0x04) || starts(0x50,0x4b,0x05,0x06) -> "zip"
            starts(0x37,0x7a,0xbc,0xaf,0x27,0x1c) -> "7z"
            starts(0x52,0x61,0x72,0x21,0x1a,0x07) -> "rar"
            else -> error("Unsupported archive signature")
        }
        if (file.extension == extension) return file
        val renamed = File(file.parentFile,"${file.nameWithoutExtension}.$extension")
        check(!renamed.exists())
        check(file.renameTo(renamed))
        return renamed
    }

    /** SAF library folders are packaged without accessing arbitrary filesystem paths. */
    fun packFolder(context: Context, uri: android.net.Uri, target: File, checkActive: () -> Unit = {}) {
        val root = androidx.documentfile.provider.DocumentFile.fromTreeUri(context,uri)
            ?: error("Choose a downloaded Nexus library folder")
        var visited = 0
        var bytes = 0L
        val paths = hashSetOf<String>()
        ZipOutputStream(target.outputStream().buffered()).use { output ->
            fun walk(dir: androidx.documentfile.provider.DocumentFile, prefix: String, depth: Int) {
                require(depth <= 24) { "Library folder depth limit" }
                for (child in dir.listFiles()) {
                    checkActive()
                    require(++visited <= 12_000) { "Library folder entry limit" }
                    val name = child.name ?: error("Unnamed library entry")
                    require('/' !in name)
                    val path = safePath(if (prefix.isEmpty()) name else "$prefix/$name")
                    require(paths.add(path.lowercase(Locale.ROOT))) { "Ambiguous library path" }
                    if (child.isDirectory) walk(child,path,depth+1)
                    else if (child.isFile && (isArchive(name) || name.equals("Mods.html",true) ||
                        name.equals("cinderbox-batch.json",true) || path.contains("/Pictures/",true))) {
                        output.putNextEntry(ZipEntry(path))
                        val limit = if (isArchive(name)) MAX_ARCHIVE else if (name.endsWith(".html",true) ||
                            name.endsWith(".json",true)) MAX_CATALOG else MAX_IMAGE
                        val input = context.contentResolver.openInputStream(child.uri) ?: error("Cannot read library file")
                        input.use { bytes += bounded(it,output,limit,checkActive) }
                        require(bytes <= MAX_CONTAINER) { "Library exceeds 4 GiB" }
                        output.closeEntry()
                    }
                }
            }
            walk(root,"",0)
        }
    }

    fun normalize(context: Context, input: File, work: File, checkActive: () -> Unit = {},
                  previousPayloads: Set<String> = emptySet(), progress: (Int, Int) -> Unit): Result {
        require(input.isFile && input.length() in 1..MAX_CONTAINER)
        val parser = ModManifestParser()
        val metadata = OfflineBatchCatalog(context)
        val budget = ZipBudget(MAX_FILES * MAX_REVIEW_PARTS, 128L * 1024 * 1024, MAX_EXPANDED)
        val parts = mutableListOf<Part>()
        var current: ZipOutputStream? = null
        var currentFile: File? = null
        var currentBytes = 0L
        var currentFiles = 0
        val partIds = hashSetOf<String>()
        val destinationNames = hashSetOf<String>()
        val leafNames = hashMapOf<String,String>()
        var allCount = 0
        var duplicates = 0
        val seenPayloads = previousPayloads.toMutableSet()
        val metadataWrites = mutableListOf<Triple<ModManifest, CatalogRow, ByteArray?>>()
        fun closePart() {
            current?.close()
            current = null
            currentFile?.let {
                require(it.length() in 1..MAX_ARCHIVE) { "Normalized mod archive exceeds 1 GiB" }
                parts += Part(it,partIds.size)
            }
            currentFile = null
            currentBytes = 0
            currentFiles = 0
            partIds.clear()
        }
        fun outputFor(id: String, files: Int, bytes: Long): ZipOutputStream {
            require(files in 1..MAX_FILES && bytes in 1..PART_PAYLOAD_BYTES) { "One mod exceeds the install transaction budget" }
            if (current != null && (id in partIds || currentFiles + files > MAX_FILES ||
                    currentBytes + bytes > PART_PAYLOAD_BYTES)) closePart()
            if (current == null) {
                require(parts.size < MAX_REVIEW_PARTS) { "Batch needs more than 24 review parts; select a smaller browser export" }
                currentFile = File(work,"normalized-${parts.size + 1}.zip")
                current = ZipOutputStream(currentFile!!.outputStream().buffered())
            }
            check(partIds.add(id))
            currentFiles += files
            currentBytes += bytes
            allCount++
            return requireNotNull(current)
        }
        var index = 0
        fun appendArchive(nested: File, row: CatalogRow?, picture: ByteArray?, depth: Int = 0) {
            require(depth <= 4 && index < 500) { "Nested archive depth or count limit exceeded" }
            val itemIndex = index++
            val dest = File(work, "payload-$itemIndex").apply { check(mkdir()) }
            try {
                extract(nested, dest, budget, checkActive)
                val manifests = dest.walkTopDown().filter { it.isFile && it.name.equals("manifest.json", true) }.toList()
                val roots = manifests.map { it.parentFile!! }.toHashSet()
                require(roots.none { root -> generateSequence(root.parentFile) { it.parentFile }
                    .takeWhile { it.toPath().startsWith(dest.toPath()) }.any { it in roots } }) { "Nested mod manifests are ambiguous" }
                val nestedMembers = dest.walkTopDown().filter { file ->
                    file.isFile && isArchive(file.name) && roots.none { file.toPath().startsWith(it.toPath()) }
                }.sortedBy { it.relativeTo(dest).invariantSeparatorsPath }.toList()
                require(manifests.isNotEmpty() || nestedMembers.isNotEmpty()) { "No SMAPI manifests in ${nested.name}" }
                val archiveIds = hashSetOf<String>()
                manifests.sortedBy { it.relativeTo(dest).invariantSeparatorsPath }.forEachIndexed { ordinal, manifestFile ->
                    require(manifestFile.length() in 1..262144)
                    val manifest = requireNotNull(parser.parse(manifestFile.readText())) { "Invalid SMAPI manifest" }
                    val id = ModUpdatePolicy.normalizedId(manifest.uniqueID)
                    val root = manifestFile.parentFile!!
                    val files = root.walkTopDown().filter { it.isFile }.sortedBy {
                        it.relativeTo(root).invariantSeparatorsPath
                    }.toList()
                    // Identity is a digest of every path and file byte, not a version or ZIP name.
                    // Ignore only manifest filename casing, which the normalizer canonicalizes.
                    val hash = MessageDigest.getInstance("SHA-256")
                    files.forEach { file ->
                        val path = (if (file == manifestFile) "manifest.json"
                            else file.relativeTo(root).invariantSeparatorsPath).toByteArray(Charsets.UTF_8)
                        hash.update(java.nio.ByteBuffer.allocate(12).putInt(path.size).putLong(file.length()).array())
                        hash.update(path)
                        file.inputStream().use { stream ->
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                checkActive()
                                val n = stream.read(buffer)
                                if (n < 0) break
                                hash.update(buffer, 0, n)
                            }
                        }
                    }
                    val fingerprint = hash.digest().joinToString("") { "%02x".format(it) }
                    if (!seenPayloads.add(fingerprint)) {
                        duplicates++
                        return@forEachIndexed
                    }
                    require(archiveIds.add(id)) { "Conflicting mod ID within one downloaded archive: ${manifest.uniqueID}" }
                    require(seenPayloads.size <= 5000) { "Too many distinct mod payloads in one import" }
                    val out = outputFor(id, files.size, files.sumOf { it.length() })
                    val baseLeaf = (if (root == dest) manifest.name else root.name)
                        .replace(Regex("[^a-zA-Z0-9._ -]"), "_").trim().trimStart('.').take(150)
                        .ifBlank { "Mod-${itemIndex}-$ordinal" }
                    val leaf = leafNames.getOrPut(id) {
                        var name = baseLeaf
                        var suffix = 0
                        while (!destinationNames.add(name.lowercase(Locale.ROOT))) {
                            suffix++
                            name = "${baseLeaf.take(100)}-${id.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(40)}-$suffix"
                        }
                        name
                    }
                    val prefix = "item-$itemIndex-$ordinal/$leaf"
                    files.forEach { file ->
                        checkActive()
                        val relative = file.relativeTo(root).invariantSeparatorsPath
                        val target = if (file == manifestFile) "manifest.json" else relative
                        out.putNextEntry(ZipEntry("$prefix/$target").apply { time = 0L })
                        file.inputStream().use { bounded(it, out, 128L * 1024 * 1024, checkActive) }
                        out.closeEntry()
                    }
                    if (row != null) metadataWrites += Triple(manifest,row,picture)
                }
                nestedMembers.forEach { member ->
                    checkActive()
                    appendArchive(detectFormat(member), row, picture, depth + 1)
                }
            } finally { dest.deleteRecursively() }
        }
        try {
        if (input.extension == "zip") ZipFile(input).use { zip ->
            val items = entries(zip)
            val direct = items.any { it.name.substringAfterLast('/').equals("manifest.json", true) }
            // Direct and mixed archives use the same manifest discovery and deduplication.
            // Archives inside a genuine mod root are assets, not additional install requests.
            if (direct) {
                require(input.length() <= MAX_ARCHIVE) { "Mod archive exceeds 1 GiB" }
                appendArchive(input, null, null)
                closePart()
                return Result(parts.toList(), allCount, 0, allCount > 1, seenPayloads, duplicates)
            }
            val members = items.filter { isArchive(it.name) }
            require(members.isNotEmpty() && members.size <= 500) { "No supported mod archives in ZIP" }
            val catalog = listOf("Mods.html", "cinderbox-batch.json").fold(emptyMap<String,CatalogRow>()) { found, name ->
                val entry = items.firstOrNull { it.name.equals(name,true) }
                found + (entry?.let { runCatching {
                    val bytes = java.io.ByteArrayOutputStream()
                    zip.getInputStream(it).use { input -> bounded(input,bytes,MAX_CATALOG) }
                    catalog(bytes.toString("UTF-8"),name.endsWith(".html"))
                }.getOrDefault(emptyMap()) }.orEmpty())
            }
            var nestedBytes = 0L
            var imageBytes = 0L
            val pictures = hashMapOf<String, ByteArray?>()
            for ((i, entry) in members.withIndex()) {
                    val nested = File(work, "member-$i.${entry.name.substringAfterLast('.').lowercase(Locale.ROOT)}")
                    try {
                        nestedBytes += zip.getInputStream(entry).use { src -> nested.outputStream().use { bounded(src,it,MAX_ARCHIVE,checkActive) } }
                        require(nestedBytes <= MAX_CONTAINER) { "Nested archive byte limit exceeded" }
                        val row = catalog[entry.name]
                        val picture = row?.picture?.let { path ->
                            if (pictures.containsKey(path)) pictures[path] else {
                                val bytes = runCatching {
                                    require(imageBytes < 16L * MAX_IMAGE)
                                    val image = requireNotNull(zip.getEntry(path))
                                    val buf = java.io.ByteArrayOutputStream()
                                    zip.getInputStream(image).use { bounded(it,buf,MAX_IMAGE) }
                                    buf.toByteArray().takeIf { OfflineBatchCatalog.validPicture(it) }
                                }.getOrNull()
                                imageBytes += bytes?.size ?: 0
                                pictures[path] = bytes
                                bytes
                            }
                        }
                        appendArchive(detectFormat(nested),row,picture)
                        progress(i+1,members.size)
                    } finally { nested.delete(); File(work,"member-$i.zip").delete(); File(work,"member-$i.7z").delete(); File(work,"member-$i.rar").delete() }
                }
        } else {
            appendArchive(input,null,null)
            progress(1,1)
        }
        closePart()
        } finally { current?.close() }
        require(parts.isNotEmpty() || duplicates > 0) { "No mod archive parts produced" }
        // Advisory only: never associate the catalog with an actual Nexus download receipt.
        metadataWrites.forEach { (manifest,row,picture) -> runCatching { metadata.save(manifest,row,picture) } }
        return Result(parts.toList(), allCount, metadataWrites.size, true, seenPayloads, duplicates)
    }
}

/** Version-qualified, app-private, bounded advisory metadata. Not download provenance. */
class OfflineBatchCatalog(context: Context) {
    private val root = File(context.noBackupFilesDir, "offline-batch-catalog")
    data class Info(val modId: String, val fileId: String, val name: String, val author: String,
        val summary: String, val description: String, val category: String, val picture: File?)
    private fun key(manifest: ModManifest): String = MessageDigest.getInstance("SHA-256")
        .digest((manifest.uniqueID.lowercase(Locale.ROOT) + "\u0000" + manifest.version).toByteArray())
        .joinToString("") { "%02x".format(it) }
    companion object {
        fun validPicture(bytes: ByteArray): Boolean {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
            return options.outWidth in 1..4096 && options.outHeight in 1..4096 &&
                options.outMimeType in setOf("image/png","image/jpeg","image/webp")
        }
    }
    @Synchronized internal fun save(manifest: ModManifest, row: BatchArchiveImport.CatalogRow, image: ByteArray?) {
        check(root.isDirectory || root.mkdirs())
        // Catalog claims may only decorate manifests whose own UpdateKeys confirm the listing ID.
        if (manifest.updateKeys.none { it.equals("Nexus:${row.modId}",true) }) return
        val key = key(manifest)
        val imageFile = File(root,"$key.img")
        if (image != null && image.size <= 2 * 1024 * 1024 && validPicture(image)) imageFile.writeBytes(image)
        val file = File(root,"$key.json")
        val temp = Files.createTempFile(root.toPath(),"catalog-",".tmp").toFile()
        try {
            temp.writeText(JSONObject().apply {
                put("modId",row.modId);put("fileId",row.fileId);put("name",row.name);put("author",row.author)
                put("summary",row.summary);put("description",row.description);put("category",row.category)
            }.toString())
            Files.move(temp.toPath(),file.toPath(),java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        } finally { temp.delete() }
        // Rebuildable presentation cache, never allow a browser library to exhaust storage.
        val cached = root.listFiles().orEmpty().filter { it.isFile }.sortedByDescending { it.lastModified() }
        var size = 0L
        cached.forEach { size += it.length(); if (size > 128L * 1024 * 1024) it.delete() }
    }
    fun read(manifest: ModManifest): Info? = runCatching {
        val key = key(manifest)
        val file = File(root,"$key.json")
        require(file.isFile && file.length() <= 32 * 1024)
        val data = JSONObject(file.readText())
        Info(data.getString("modId"),data.getString("fileId"),data.getString("name"),data.getString("author"),
            data.getString("summary"),data.getString("description"),data.getString("category"),
            File(root,"$key.img").takeIf { it.isFile })
    }.getOrNull()
}
