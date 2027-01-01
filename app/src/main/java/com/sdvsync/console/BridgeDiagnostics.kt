package com.sdvsync.console

/** Additive poll_v1 diagnostics. Only allowlisted statuses and bounded numeric
 * versions cross the UI boundary; absence means an older, compatible v1 peer. */
internal enum class BridgeQueueStatus(val wire: String, val explanation: String) {
    READY("ready", "SMAPI command queue resolved"),
    CORE_MISSING("core_missing", "Unsupported SMAPI runtime: SCore not found"),
    SINGLETON_UNAVAILABLE("singleton_unavailable", "SMAPI core instance unavailable"),
    QUEUE_MISSING("queue_missing", "SMAPI command queue unavailable"),
    QUEUE_SIGNATURE_MISMATCH("queue_signature_mismatch", "Unsupported SMAPI command queue signature"),
    QUEUE_PROBE_FAILED("queue_probe_failed", "SMAPI queue compatibility check failed"),
    TICK_HOOK_FAILED("tick_hook_failed", "Could not subscribe to SMAPI game ticks"),
    UNKNOWN("unknown", "Unsupported bridge diagnostic; commands unavailable")
}

internal enum class BridgeCatalogStatus(val wire: String) {
    READY("ready"), PENDING("pending"), UNAVAILABLE("unavailable"), UNKNOWN("unknown")
}

internal data class BridgeDiagnostics(
    val version: String?,
    val smapiAssembly: String?,
    val queue: BridgeQueueStatus,
    val catalog: BridgeCatalogStatus,
    val chat: String? = null, val execution: String? = null, val output: String? = null,
    val nativeConsole: String? = null
) {
    val allowsCommands: Boolean get() = version != null && queue == BridgeQueueStatus.READY
    val label: String get() = buildString {
        append("Bridge ").append(version ?: "unknown")
        if (smapiAssembly != null) append(" · SMAPI assembly ").append(smapiAssembly)
        if (chat != null) append(" · Chat ").append(chat)
        if (execution != null) append(" · Execution ").append(execution)
        if (output != null) append(" · Output ").append(output)
        if (nativeConsole != null) append(" · Native console ").append(nativeConsole)
    }
    val queueMessage: String get() = if (version == null) BridgeQueueStatus.UNKNOWN.explanation else queue.explanation

    companion object {
        const val BUNDLED_VERSION = "1.4.1"
        private val numericVersion = Regex("[0-9]{1,6}(\\.[0-9]{1,6}){1,3}")
        private fun capability(value: String?) = value?.takeIf { it == "ready" || it == "unavailable" }
        fun fromWire(version: String?, assembly: String?, queue: String?, catalog: String?,
            chat: String? = null, execution: String? = null, output: String? = null, nativeConsole: String? = null): BridgeDiagnostics =
            BridgeDiagnostics(version?.takeIf { it.length <= 28 && numericVersion.matches(it) },
                assembly?.takeIf { it.length <= 28 && numericVersion.matches(it) },
                BridgeQueueStatus.entries.firstOrNull { it.wire == queue } ?: BridgeQueueStatus.UNKNOWN,
                BridgeCatalogStatus.entries.firstOrNull { it.wire == catalog } ?: BridgeCatalogStatus.UNKNOWN,
                capability(chat), capability(execution), capability(output), capability(nativeConsole))
    }
}
