package com.sdvsync.mods

/** Process-only consent for exact already known download jobs, never a global auto-install policy. */
internal object ModReplacementChoices {
    private val choices = mutableMapOf<String, ModReplacementMode>()
    private fun canonical(id: String) = runCatching {
        java.util.UUID.fromString(id).toString() == id
    }.getOrDefault(false)

    @Synchronized fun select(current: String, pendingIds: Set<String>, mode: ModReplacementMode,
                             applyToBatch: Boolean) {
        val eligible = (pendingIds + current).filter(::canonical).toSet()
        choices.keys.retainAll(eligible)
        if (canonical(current)) choices[current] = mode
        if (applyToBatch && canonical(current)) eligible.forEach { choices[it] = mode }
    }
    @Synchronized fun mode(id: String): ModReplacementMode? = choices[id]
    @Synchronized fun forget(id: String) { choices.remove(id) }
}
