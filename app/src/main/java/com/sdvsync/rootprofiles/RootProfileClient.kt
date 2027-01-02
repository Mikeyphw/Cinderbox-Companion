package com.sdvsync.rootprofiles

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class RootProfileAction(val command: String, val needsPlan: Boolean) {
    STATUS("status", false), INVENTORY("root_inventory", false), PREPARE("prepare", true), REFRESH("refresh", true),
    LAUNCH("launch", true), SYNC_LAUNCH("sync_launch", true), RECOVER("recover", false),
    NATIVE_STATUS("native_status", false), NATIVE_LAUNCH("native_launch", true),
    NATIVE_CLEAR("native_clear", false), NATIVE_REFRESH("native_refresh", true), NATIVE_INSTALL_GUARD("native_install_guard", false)
}

internal data class RootProfileResult(val code: Int, val fields: Map<String, String>, val output: String) {
    val success: Boolean get() = code == 0 && fields["protocol"] == "1" && fields["error"] == null
    val launched: Boolean get() = success && fields["launch"] == "READY" && fields["session"] == "ACTIVE"
    val nativeLaunch: Boolean get() = launched && fields["activation"] == "NATIVE"
    val description: String get() = fields["error"]?.let { error ->
        when (error) {
            "APP_PARENT", "APP_PARENT_ALIAS", "APP_PARENT_MCS" -> "Cinderbox private storage is not accessible or its identity could not be verified in the root mount namespace. No permissions were changed."
            "APK_CHANGED_REQUALIFY" -> "Cinderbox was updated. Root launch is blocked until the new APK is qualified. Your private library is retained."
            "NATIVE_RELEASE_UNQUALIFIED" -> "No Android-qualified native SMAPI release is pinned yet. Your installed SMAPI and mods are unchanged."
            "NATIVE_RUNTIME_UNVERIFIED" -> "The installed SMAPI does not match the qualified native build."
            "NATIVE_MODULE_REQUIRED" -> "Update the KernelSU module to the native SMAPI version."
            "NATIVE_OVERRIDE_ACTIVE" -> "Clear the persistent native profile before using isolated bind mode."
            "NATIVE_MARKER_UNKNOWN" -> "An unrecognized Mods-path file was retained. No profile was overwritten."
            "NATIVE_LAUNCH_FAILED" -> "Profile was published, but Cinderbox did not open. You can retry opening it normally."
            "MOD24_MODULE_REQUIRED" -> "Update the KernelSU module to the CB-MOD24 inventory version."
            "ROOT05_MODULE_REQUIRED" -> "Update the KernelSU module to CB-ROOT05 before launching."
            "STOP_CINDERBOX_FIRST" -> "Close Cinderbox completely before preparing or launching a root profile."
            "REFRESH_REQUIRED" -> "The stock mod version changed. Use Refresh private library before launching."
            "UPDATE_CONFLICT_RETAINED" -> "Both the private mod and its stock update changed the same file. Both copies are retained; nothing was published."
            "BUSY_OR_FLOCK_UNAVAILABLE" -> "Root backend is busy or kernel locking is unavailable."
            "SESSION_ACTIVE_OR_RECOVERY_REQUIRED" -> "Previous root session still exists. Stop it safely or recover before launching."
            "LIBRARY_IDENTITY_CHANGED", "LIBRARY_PERMISSIONS_CHANGED" -> "Private library ownership, label or identity changed. No files were relabeled."
            else -> "Root backend refused: " + (fields["first_error"] ?: error)
        }
    } ?: if (success) {
        if (nativeLaunch) "Native profile active. Launch Cinderbox normally; no bind preparation is required."
        else if (launched) "Root profile active. You can press Play in Cinderbox."
        else "Root backend: ${fields["status"] ?: "ready"}" +
            (fields["imported"]?.let { " · $it new versions, ${fields["reused"] ?: "0"} reused" } ?: "")
    } else "Root module unavailable, denied, interrupted, or incompatible. KernelSU mount-master (-M) access is required."
}

/** KernelSU mount-master is required because Android isolates other apps'
 * private data from Companion's mount namespace. This only selects the
 * wrapper's starting namespace; the module itself independently verifies
 * and enters the game's isolated namespace before binding. Never retry
 * an operation using a different root context. */
internal fun rootProfileCommand(action: RootProfileAction): List<String> = listOf(
    "/system/bin/su", "-M", "-c",
    "/system/bin/sh /data/adb/modules/cinderbox_companion_root04/bin/cbroot04 ${action.command}"
)

/** Explicit calls only. No root access is requested by screen composition or app startup.
 * The module accepts a bounded TSV over stdin, never a command from the UI. */
internal class RootProfileClient {
    suspend fun run(action: RootProfileAction, plan: RootProfilePlan? = null,
                    onEvent: (String, String) -> Unit = { _, _ -> }): RootProfileResult =
        withContext(Dispatchers.IO) {
            require(action.needsPlan == (plan != null))
            require(!action.name.startsWith("NATIVE_") || !com.sdvsync.BuildConfig.CBNX_LAB) { "Native SMAPI is unavailable in the isolated lab" }
            require(action != RootProfileAction.NATIVE_INSTALL_GUARD) { "Interactive native install guard required" }
            val bytes = if (action == RootProfileAction.SYNC_LAUNCH || action == RootProfileAction.REFRESH || action == RootProfileAction.NATIVE_LAUNCH || action == RootProfileAction.NATIVE_REFRESH)
                requireNotNull(plan).encodeVerified() else plan?.encode() ?: ByteArray(0)
            val process = try {
                ProcessBuilder(rootProfileCommand(action)).redirectErrorStream(true).start()
            } catch (e: Exception) {
                return@withContext RootProfileResult(-1, emptyMap(), e.message.orEmpty().take(1024))
            }
            // On cancellation do not kill a root namespace holder. The root lock and
            // journal allow recovery from the next explicit call.
            val buffer = StringBuilder()
            val fields = linkedMapOf<String, String>()
            try {
                runCatching { process.outputStream.use { it.write(bytes) } }
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (buffer.length < 64 * 1024) buffer.append(line.take(2048)).append('\n')
                        if (line.startsWith("CB_ROOT04\t")) {
                            val parts = line.split('\t', limit = 3)
                            if (parts.size == 3 && parts[1].length <= 64 && parts[2].length <= 4096) {
                                // Multiple nested protocol banners are expected, but incompatible
                                // versions fail closed rather than being silently overridden.
                                if (parts[1] == "protocol" && fields["protocol"] != null && fields["protocol"] != parts[2])
                                    fields["error"] = "PROTOCOL_MISMATCH"
                                else {
                                    if (parts[1] == "error" && fields["error"] != null)
                                        fields.putIfAbsent("first_error", fields.getValue("error"))
                                    fields[parts[1]] = parts[2]
                                    onEvent(parts[1], parts[2])
                                }
                            }
                        }
                    }
                }
                val code = process.waitFor()
                if (action == RootProfileAction.INVENTORY && fields["error"] == "COMMAND") fields["error"] = "MOD24_MODULE_REQUIRED"
                if (action == RootProfileAction.SYNC_LAUNCH && fields["backend"] != "root05" && fields["error"] == "COMMAND")
                    fields["error"] = "ROOT05_MODULE_REQUIRED"
                if (action.name.startsWith("NATIVE_") && fields["native_protocol"] != "1" && fields["error"] == "COMMAND")
                    fields["error"] = "NATIVE_MODULE_REQUIRED"
                RootProfileResult(code, fields, buffer.toString())
            } catch (e: Exception) {
                RootProfileResult(-1, fields, buffer.append(e.message.orEmpty().take(1024)).toString())
            }
        }
}
