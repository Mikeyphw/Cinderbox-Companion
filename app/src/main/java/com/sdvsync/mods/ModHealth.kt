package com.sdvsync.mods

import com.sdvsync.local.PlatformStoragePaths
import com.sdvsync.mods.models.ModManifest
import com.sdvsync.mods.models.InstalledMod
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.Locale

enum class ModHealthSeverity { BLOCKING, WARNING, INFO }

data class ModHealthIssue(
    val code: String,
    val severity: ModHealthSeverity,
    val path: String,
    val message: String,
    val guidance: String,
    val relatedPaths: List<String> = emptyList()
)

data class ModHealthEntry(val path: String, val manifest: ModManifest, val enabled: Boolean)

data class ModHealthReport(
    val root: String,
    val entries: List<ModHealthEntry>,
    val issues: List<ModHealthIssue>,
    val visitedEntries: Int,
    val complete: Boolean,
    val omittedIssues: Int,
    val scannedAt: Long = System.currentTimeMillis()
)

data class SmapiLogFinding(val line: Int, val level: String, val text: String)
data class SmapiLogReport(
    val apiVersion: String?,
    val gameVersion: String?,
    val findings: List<SmapiLogFinding>,
    val errorCount: Int,
    val warningCount: Int,
    val truncated: Boolean,
    val conflictingVersions: Boolean
)

/** Diagnostic observations only. Never an inventory/transaction authorization or a recovery operation. */
internal object ModHealth {
    private const val MAX_DEPTH = 48
    private const val MAX_ENTRIES = 250_000
    private const val MAX_MODS = 10_000
    private const val MAX_ISSUES = 2_000
    private const val MAX_MANIFEST = 262_144
    private const val MAX_MANIFEST_BYTES = 32 * 1024 * 1024
    private val noFollow = LinkOption.NOFOLLOW_LINKS
    private fun id(value: String) = value.lowercase(Locale.ROOT)
    private fun reserved(name: String) = listOf(".m5-", ".m8-", ".m9-batch-", ".m25-")
        .any { name.startsWith(it, ignoreCase = true) }

    /** The root name is never inferred from a user-entered path or a log line. */
    fun scan(root: File, parse: (String) -> ModManifest?): ModHealthReport {
        val entries = mutableListOf<ModHealthEntry>()
        val issues = mutableListOf<ModHealthIssue>()
        var visited = 0
        var manifestBytes = 0
        var omitted = 0
        var complete = true
        var stopped = false
        fun add(code: String, severity: ModHealthSeverity, path: String, message: String,
                guidance: String, related: List<String> = emptyList()) {
            if (issues.size < MAX_ISSUES) issues += ModHealthIssue(code, severity, path, message,
                if (related.size > 64) "$guidance Only the first 64 of ${related.size} related paths are shown; inspect the complete inventory manually." else guidance,
                related.take(64))
            else omitted++
        }
        fun unsafe(code: String, path: String, message: String, guidance: String) {
            complete = false
            add(code, ModHealthSeverity.BLOCKING, path, message, guidance)
        }
        fun report() = ModHealthReport(root.absolutePath, entries.sortedBy { it.path },
            issues.sortedWith(compareBy<ModHealthIssue> { it.severity.ordinal }.thenBy { it.path }.thenBy { it.code }),
            visited, complete, omitted)
        val path = root.toPath()
        if (!PlatformStoragePaths.inspect(root).safe || Files.isSymbolicLink(path)) {
            unsafe("UNSAFE_ROOT", "", "Mods root is unsafe or unavailable.",
                "Check the configured game path and storage access. Do not follow a linked Mods directory.")
            return report()
        }
        if (!Files.isDirectory(path, noFollow)) {
            unsafe("MISSING_ROOT", "", "Mods directory is missing or inaccessible.",
                "Check file access and the selected Cinderbox game directory, then rescan.")
            return report()
        }
        val canonicalRoot = try { root.canonicalFile.toPath() } catch (_: Exception) {
            unsafe("UNSAFE_ROOT", "", "Mods root cannot be resolved.", "Check storage access and rescan.")
            return report()
        }
        fun walk(dir: Path, relative: String, depth: Int, containingMod: Boolean): Boolean {
            if (stopped) return false
            if (depth > MAX_DEPTH || Files.isSymbolicLink(dir)) {
                unsafe("UNSAFE_PATH", relative, "Linked or excessively deep directory.",
                    "Inspect this folder manually; do not follow links or merge nested mods.")
                return false
            }
            val children = mutableListOf<Path>()
            try {
                if (!dir.toFile().canonicalFile.toPath().startsWith(canonicalRoot))
                    throw IllegalArgumentException("outside Mods")
                Files.newDirectoryStream(dir).use { stream ->
                    for (child in stream) {
                        if (++visited > MAX_ENTRIES) {
                            stopped = true
                            unsafe("SCAN_LIMIT", relative, "Inventory scan limit reached.", "Reduce the folder tree or inspect the remaining folders manually.")
                            break
                        }
                        if (depth == 0 && reserved(child.fileName.toString())) continue
                        children.add(child)
                    }
                }
            } catch (_: Exception) {
                unsafe("UNREADABLE", relative, "Cannot read this directory.",
                    "Check permissions and storage availability; keep this folder unchanged until it can be read.")
                return false
            }
            if (stopped) return false
            children.sortBy { it.fileName.toString() }
            fun childPath(child: Path): String =
                listOf(relative, child.fileName.toString()).filter { it.isNotEmpty() }.joinToString("/")
            for (group in children.groupBy { id(it.fileName.toString()) }.values.filter { it.size > 1 }) {
                complete = false
                add("CASE_COLLISION", ModHealthSeverity.BLOCKING, relative, "Names differ only by case.",
                    "Back up both entries. Rename the conflicting copies manually; never overwrite one with the other.",
                    group.map(::childPath))
            }
            val manifests = children.filter { it.fileName.toString().equals("manifest.json", true) }
            val hasManifest = manifests.isNotEmpty()
            var discovered = hasManifest
            if (hasManifest) {
                for (manifestFile in manifests) {
                    val rel = childPath(manifestFile)
                    if (manifestFile.fileName.toString() != "manifest.json" || manifests.size != 1 ||
                        depth == 0 || containingMod || !ModTreePaths.valid(relative) ||
                        !Files.isRegularFile(manifestFile, noFollow)) {
                        unsafe("MANIFEST_LAYOUT", rel, "Manifest is misnamed, linked, at Mods root, or nested inside another mod.",
                            "Compare the folder with the original archive. Keep each mod's manifest at its own leaf folder; back up before reorganizing.")
                        continue
                    }
                    val manifest = try {
                        Files.newInputStream(manifestFile, StandardOpenOption.READ, noFollow).use {
                            val bytes = readBounded(it, MAX_MANIFEST)
                            manifestBytes += bytes.size
                            if (manifestBytes > MAX_MANIFEST_BYTES) {
                                stopped = true
                                null
                            } else {
                                val text = bytes.toString(Charsets.UTF_8)
                                if ('\uFFFD' in text || '\u0000' in text) null else parse(text)
                            }
                        }
                    } catch (_: Exception) { null }
                    if (stopped) {
                        unsafe("SCAN_LIMIT", rel, "Total manifest byte limit reached.", "Inspect the remaining mods manually.")
                        break
                    }
                    if (manifest == null || manifest.name.isBlank() || manifest.uniqueID.isBlank() ||
                        manifest.version.isBlank() || manifest.uniqueID.any { it.isISOControl() }) {
                        unsafe("INVALID_MANIFEST", rel, "Manifest is invalid, unreadable, oversized, or missing Name, Version or UniqueID.",
                            "Back up the mod/configuration. Check manifest.json against the original archive or reinstall the correct version after resolving the inventory.")
                    } else if (entries.size >= MAX_MODS) {
                        stopped = true
                        unsafe("SCAN_LIMIT", rel, "Mod count limit reached.", "Inspect remaining folders manually.")
                    } else {
                        entries += ModHealthEntry(relative, manifest,
                            !ModTreePaths.disabled(relative) && !relative.substringAfterLast('/').endsWith(".disabled"))
                    }
                }
            }
            var directFiles = false
            var hasDirectories = false
            for (child in children) {
                if (stopped) break
                val rel = childPath(child)
                if (Files.isSymbolicLink(child)) {
                    unsafe("LINK", rel, "Symbolic link was not followed.",
                        "Inspect the link with a file manager. Back up and replace links with real folders if appropriate; do not delete the target.")
                } else if (Files.isDirectory(child, noFollow)) {
                    hasDirectories = true
                    if (!hasManifest && !containingMod && !ModTreePaths.valid(rel)) {
                        unsafe("UNSAFE_PATH", rel, "Invalid organizational folder path.",
                            "Back up the directory and choose a safe ordinary folder name.")
                    } else {
                        val nested = walk(child, rel, depth + 1, containingMod || hasManifest)
                        discovered = discovered || nested
                    }
                } else if (Files.isRegularFile(child, noFollow)) {
                    if (child !in manifests) directFiles = true
                } else unsafe("SPECIAL_ENTRY", rel, "Unsupported or inaccessible filesystem entry.",
                    "Inspect the entry manually without opening or deleting it.")
            }
            if (depth == 0) {
                for (loose in children.filter { Files.isRegularFile(it, noFollow) &&
                    it !in manifests && it.fileName.toString().endsWith(".dll", ignoreCase = true) }) {
                    add("LOOSE_DLL", ModHealthSeverity.WARNING, childPath(loose),
                        "DLL directly under Mods has no containing manifest.",
                        "Compare with the original mod archive and keep the DLL with its intended manifest after backing up.")
                }
            }
            // Assets within a valid/invalid mod are not standalone mods. Categories with descendant
            // manifests are legitimate; a genuinely empty category may be intentionally reserved.
            if (depth > 0 && !containingMod && !hasManifest && !discovered) {
                if (children.isEmpty()) add("EMPTY_FOLDER", ModHealthSeverity.INFO, relative,
                    "Empty folder (possibly an intentional category).",
                    "Keep it if used for organization. If unexpected, compare with the original mod archive.")
                else if (directFiles && !hasDirectories)
                    add("NO_MANIFEST", ModHealthSeverity.WARNING, relative,
                        "Folder contains files but no manifest.json.",
                        "Check whether this is an incomplete mod or unrelated files. Keep a backup; do not create a guessed manifest.")
                else if (directFiles)
                    add("NO_MANIFEST", ModHealthSeverity.WARNING, relative,
                        "Files in a folder with no discovered mod manifest.",
                        "Inspect folder structure and original archive before moving any files.")
            }
            return discovered
        }
        walk(path, "", 0, false)
        val byId = entries.groupBy { id(it.manifest.uniqueID) }
        val pathsById = byId.mapValues { (_, copies) -> copies.map { it.path } }
        for ((key, copies) in byId) {
            if (copies.size > 1) add("DUPLICATE_ID", ModHealthSeverity.BLOCKING, copies.first().path,
                "Duplicate UniqueID: $key (${copies.size} copies).",
                "Compare versions and configurations at every listed path. Back up both copies; retain one intended installation outside any ambiguity. Disabling alone does not resolve duplicate identity.",
                pathsById.getValue(key))
        }
        for (mod in entries.filter { it.enabled }) {
            val manifest = mod.manifest
            val dependencies = ModDependencyPolicy.dependencies(manifest).map { Triple(it.uniqueID, it.minimumVersion, it.isRequired) } +
                listOfNotNull(ModDependencyPolicy.contentPackFor(manifest)?.let { Triple(it.uniqueID, it.minimumVersion, true) })
            for ((requiredId, minimum, required) in dependencies.distinct()) {
                val providers = byId[id(requiredId)].orEmpty()
                val provider = providers.singleOrNull()
                val severity = if (required) ModHealthSeverity.BLOCKING else ModHealthSeverity.INFO
                val label = if (required) "Required" else "Optional"
                when {
                    providers.isEmpty() -> add("MISSING_DEPENDENCY",
                        if (!complete && required) ModHealthSeverity.WARNING else severity, mod.path,
                        "$label dependency $requiredId not found in scanned entries.",
                        "Check the mod's documented dependencies; install the correct provider only if needed.")
                    provider == null -> add("AMBIGUOUS_DEPENDENCY", severity, mod.path,
                        "$label dependency $requiredId has multiple copies.", "Resolve duplicate identity first.",
                        pathsById[id(requiredId)].orEmpty())
                    !provider.enabled -> add("DISABLED_DEPENDENCY", severity, mod.path,
                        "$label dependency $requiredId is disabled.", "Review and enable the provider via Mods if intended; do not activate it automatically.",
                        listOf(provider.path))
                    minimum != null -> when (ModCompatibility.atLeast(provider.manifest.version, minimum)) {
                        true -> Unit
                        false -> add("DEPENDENCY_VERSION", ModHealthSeverity.BLOCKING, mod.path,
                            "$label dependency $requiredId requires $minimum; found ${provider.manifest.version}.",
                            "Check the compatible provider release and review an update.", listOf(provider.path))
                        null -> add("UNKNOWN_VERSION", ModHealthSeverity.WARNING, mod.path,
                            "Cannot compare $requiredId version ${provider.manifest.version} against $minimum.",
                            "Check release metadata manually.", listOf(provider.path))
                    }
                }
            }
        }
        val inventory = entries.map { InstalledMod(it.manifest, it.path, it.path, it.enabled) }
        val graphIssues = ModCompatibility.audit(inventory).filter { it.message.startsWith("Dependency cycle:") ||
            it.message.startsWith("Required dependency cannot load:") }
        for (issue in graphIssues) {
            val entry = byId[issue.uniqueId?.let(::id) ?: continue]?.singleOrNull() ?: continue
            add(if (issue.message.startsWith("Dependency cycle:")) "DEPENDENCY_CYCLE" else "TRANSITIVE_DEPENDENCY",
                if (complete) ModHealthSeverity.BLOCKING else ModHealthSeverity.WARNING, entry.path, issue.message,
                "Review the enabled dependency chain and resolve its failing providers.")
        }
        return report()
    }

    // Loader version remains available in the log report, never as a mod-state finding.
    @Suppress("UNUSED_PARAMETER")
    fun apiIssues(report: ModHealthReport, log: SmapiLogReport?): List<ModHealthIssue> = emptyList()

    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
            if (count == -1) break
            check(count > 0) { "Input did not progress" }
            output.write(buffer, 0, count)
            require(output.size() <= limit) { "File exceeds diagnostic size limit" }
        }
        return output.toByteArray()
    }

    /** Locally analyze a user-selected text log. No raw log persistence, uploads or path inference. */
    fun analyzeLog(input: InputStream): SmapiLogReport {
        val text = readBounded(input, 4 * 1024 * 1024).toString(Charsets.UTF_8)
        require('\u0000' !in text && '\uFFFD' !in text) { "Select a UTF-8 SMAPI text log" }
        val header = Regex("\\bSMAPI\\s+([0-9]+(?:\\.[0-9]+){1,3}(?:-[A-Za-z0-9.-]+)?)\\s+with\\s+Stardew Valley\\s+([0-9]+(?:\\.[0-9]+){1,3}(?:-[A-Za-z0-9.-]+)?)", RegexOption.IGNORE_CASE)
        val level = Regex("^\\s*(?:\\[\\s*)?(?:\\d{1,2}:\\d{2}:\\d{2}(?:\\.\\d+)?\\s*\\]?\\s*)?(?:\\[\\s*)?(ERROR|WARN(?:ING)?)(?:\\s|\\])", RegexOption.IGNORE_CASE)
        val ansi = Regex("\\u001B\\[[0-9;]*[A-Za-z]")
        var errors = 0
        var warnings = 0
        var version: Pair<String, String>? = null
        var conflicting = false
        val findings = mutableListOf<SmapiLogFinding>()
        text.lineSequence().forEachIndexed { index, raw ->
            val line = ansi.replace(raw.take(8192), "").filterNot { it.isISOControl() && it != '\t' }
            header.find(line)?.let {
                val pair = it.groupValues[1] to it.groupValues[2]
                if (version != null && version != pair) conflicting = true
                version = pair
            }
            val kind = level.find(line)?.groupValues?.get(1)?.uppercase(Locale.ROOT)
            if (kind != null) {
                if (kind == "ERROR") errors++ else warnings++
                if (findings.size < 500) findings += SmapiLogFinding(index + 1,
                    if (kind == "ERROR") "ERROR" else "WARN", line.take(600))
            }
        }
        return SmapiLogReport(version?.first.takeUnless { conflicting }, version?.second.takeUnless { conflicting },
            findings, errors, warnings, errors + warnings > findings.size, conflicting)
    }
}
