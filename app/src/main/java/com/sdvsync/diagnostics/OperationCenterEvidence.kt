package com.sdvsync.diagnostics

import android.content.Context
import com.sdvsync.mods.DependencyQueue
import com.sdvsync.mods.ModDownloadJournal
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** Checks only fixed app-private markers. Never reads journal contents or external paths. */
data class OperationCenterEvidence(
    val journals: Set<String>,
    val pendingModReview: Boolean,
    val downloadStatuses: List<String>? = null,
    val reviewCount: Int? = null,
    val dependencyCount: Int? = null
)

object OperationCenterEvidenceReader {
    private val journals = mapOf(
        "m6-game-download.properties" to "download",
        "mod-operation.properties" to "mod_install",
        "m8-profile-transaction.properties" to "mod_profile",
        "m9-mod-batch.properties" to "mod_batch",
        "m25-bulk-transaction.properties" to "mod_organization",
        "m10-game-repair.properties" to "game_repair",
        "m11-save-restore.properties" to "save_restore"
    )
    fun read(context: Context): OperationCenterEvidence {
        val root = context.filesDir
        fun present(name: String): Boolean = runCatching {
            Files.exists(File(root, name).toPath(), LinkOption.NOFOLLOW_LINKS)
        }.getOrDefault(false)
        // Observe the head and backlog without calling pendingCount(), which can
        // promote a staged archive. No receipts, ZIPs or mod manifests are opened.
        val head = present("mod-review-pending.zip") || present("mod-review-pending.properties")
        val reviewCount = runCatching {
            val backlog = File(root, "mod-review-backlog")
            val entries = if (!present(backlog.name)) emptyList() else {
                check(Files.isDirectory(backlog.toPath(), LinkOption.NOFOLLOW_LINKS))
                requireNotNull(backlog.list()).filterNot { it.startsWith(".") }
            }
            val bases = entries.filter { it.endsWith(".zip") || it.endsWith(".properties") }
                .map { it.substringBeforeLast('.') }.toSet()
            (if (head) 1 else 0) + bases.size
        }.getOrNull()
        return OperationCenterEvidence(
            journals.filterKeys(::present).values.toSet(), head,
            runCatching { ModDownloadJournal(context).statusSnapshot() }.getOrNull(),
            reviewCount,
            runCatching { DependencyQueue(context).active().size }.getOrNull()
        )
    }
}
