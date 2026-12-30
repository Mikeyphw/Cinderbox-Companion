package com.sdvsync.sync

import java.security.MessageDigest

/** Exact, direction-independent conflict witness; no raw save bytes or account identifiers are persisted. */
data class SyncConflictWitness internal constructor(private val fingerprint: String) {
    companion object {
        internal fun capture(folder: String, scope: String, present: Boolean, account: Long,
            local: Map<String, ByteArray>, cloud: List<CloudFileStamp>): SyncConflictWitness {
            val md = MessageDigest.getInstance("SHA-256")
            fun field(value: String) {
                val bytes = value.toByteArray(Charsets.UTF_8)
                md.update(bytes.size.toString().toByteArray()); md.update(0.toByte()); md.update(bytes)
            }
            field(folder); field(scope); field(present.toString()); field(account.toString())
            field(local.size.toString())
            local.toSortedMap().forEach { (name, bytes) ->
                field(name); field(bytes.size.toString())
                md.update(MessageDigest.getInstance("SHA-256").digest(bytes))
            }
            field(cloud.size.toString())
            cloud.sortedBy { it.remoteIdentity }.forEach {
                field(it.remoteIdentity); field(it.name); field(it.size.toString()); field(it.sha1.lowercase()); field(it.timestamp.toString())
            }
            return SyncConflictWitness(md.digest().joinToString("") { "%02x".format(it) })
        }
    }
}

internal object SyncConflictPolicy {
    /** Only a divergent or unidentifiable destination needs a choice. */
    fun reason(direction: SyncPreviewDirection, comparison: SyncDirection,
        destinationPresent: Boolean, bothMetadataKnown: Boolean): String? {
        if (!destinationPresent) return null
        if (!bothMetadataKnown) return "Existing save metadata cannot be compared. Choose which copy to keep."
        return when {
            comparison == SyncDirection.CONFLICT || comparison == SyncDirection.SKIP ->
                "The local and cloud saves differ. Choose which copy to keep."
            direction == SyncPreviewDirection.PULL && comparison == SyncDirection.PUSH ->
                "The local save has newer progress. Choose which copy to keep."
            direction == SyncPreviewDirection.PUSH && comparison == SyncDirection.PULL ->
                "The cloud save has newer progress. Choose which copy to keep."
            else -> null
        }
    }
}
