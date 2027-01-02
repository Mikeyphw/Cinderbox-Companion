package com.sdvsync.rootprofiles

/** Advisory observations only. The stock inventory still supplies verified plan
 * paths; an unmanaged private slot must never become an installed mod silently. */
internal data class RootStoreInventory(
    val tracked: Int, val missing: Int, val changed: Int, val untracked: Int,
    val initialized: Boolean = true
) {
    val message: String get() = if (!initialized) "Private library not initialized"
        else if (missing + changed + untracked == 0) "Private library · $tracked tracked mods"
        else "Private library · $tracked tracked, $missing missing, $changed changed, $untracked untracked"
    val hasIssues: Boolean get() = missing + changed + untracked > 0
    companion object {
        fun from(result: RootProfileResult): RootStoreInventory {
            require(result.success) { result.description }
            if (result.fields["status"] == "INVENTORY_NOT_INITIALIZED") return RootStoreInventory(0,0,0,0,false)
            require(result.fields["status"] == "INVENTORY_READY")
            fun count(key: String, max: Int) = requireNotNull(result.fields[key]?.toIntOrNull()).also { require(it in 0..max) }
            val tracked = count("inventory_tracked",10000)
            val missing = count("inventory_missing",tracked)
            val changed = count("inventory_changed",tracked)
            require(missing + changed <= tracked)
            return RootStoreInventory(tracked, missing, changed, count("inventory_untracked",30000))
        }
    }
}
