package com.sdvsync.saves

/** Byte equality, not Map<..., ByteArray>.equals; preserve every unrelated destination entry. */
internal object SaveWritePolicy {
    fun sameFiles(a: Map<String, ByteArray>, b: Map<String, ByteArray>): Boolean =
        a.keys == b.keys && a.all { (key, bytes) -> b[key]?.contentEquals(bytes) == true }

    fun canCompensate(before: Map<String, ByteArray>, incoming: Map<String, ByteArray>,
        current: Map<String, ByteArray>): Boolean {
        if (!sameFiles(before.filterKeys { it !in incoming }, current.filterKeys { it !in incoming })) return false
        return incoming.all { (key, wanted) ->
            val actual = current[key]
            val original = before[key]
            if (actual == null) original == null else actual.contentEquals(wanted) || original?.contentEquals(actual) == true
        }
    }
}
