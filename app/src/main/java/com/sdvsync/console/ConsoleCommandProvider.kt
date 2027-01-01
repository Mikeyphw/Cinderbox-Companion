package com.sdvsync.console

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import com.sdvsync.BuildConfig
import org.json.JSONObject

/** Binder authenticates the caller's UID. No exported file surface, network listener or shared secret. */
class ConsoleCommandProvider : ContentProvider() {
    override fun onCreate() = true
    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = requireNotNull(context)
        val uid = Binder.getCallingUid()
        val packages = ctx.packageManager.getPackagesForUid(uid)?.toSet().orEmpty()
        if (BuildConfig.CBNX_LAB || packages != setOf("com.game.cinderbox") || callingPackage != "com.game.cinderbox")
            throw SecurityException("Cinderbox caller required")
        require(method == "poll_v1")
        val raw = extras?.getString("request") ?: throw IllegalArgumentException("Missing request")
        require(raw.length <= 65_536)
        val request = JSONObject(raw)
        require(request.getInt("version") == 1)
        val session = request.getString("session")
        require(session.matches(Regex("[0-9a-f]{32}")))
        // Missing diagnostic extension is a legacy v1 peer. An invalid extension is
        // not allowed to claim readiness, even if the wire ready flag is true.
        var diagnostics = if (request.has("bridge")) {
            val bridge = request.optJSONObject("bridge")
            BridgeDiagnostics.fromWire(bridge?.optString("version"), bridge?.optString("smapiAssembly"),
                bridge?.optString("queue"), bridge?.optString("catalog"), bridge?.optString("chat"),
                bridge?.optString("execution"), bridge?.optString("output"), bridge?.optString("nativeConsole"))
        } else null
        // Catalog is optional metadata, never an authority for command delivery.
        // A bad catalog clears suggestions rather than rejecting the authenticated poll.
        var catalog: List<CommandSuggestion>? = null
        if (!request.isNull("catalog")) {
            catalog = runCatching {
                val a = request.getJSONArray("catalog")
                require(a.length() <= 512)
                (0 until a.length()).map { index ->
                    val o = a.getJSONObject(index)
                    val name = o.getString("name")
                    val description = o.optString("description")
                    require(name.length in 1..128 && name.none { it.isISOControl() })
                    CommandSuggestion(name, description.take(300).filterNot { it.isISOControl() })
                }
            }.getOrElse {
                diagnostics = diagnostics?.copy(catalog = BridgeCatalogStatus.UNAVAILABLE)
                emptyList()
            }
        }
        val next = consoleCommands.poll(session, request.getBoolean("ready"), catalog,
            request.optString("ackId").takeIf { it.isNotEmpty() }, request.optString("ack").takeIf { it.isNotEmpty() },
            diagnostics, request.optString("resultId").takeIf { it.isNotEmpty() },
            request.optString("result").takeIf { it.isNotEmpty() })
        val result = JSONObject().put("version", 1).put("enabled", consoleCommands.state.value.enabled)
        if (next != null) result.put("id", next.id).put("command", next.command)
        return Bundle().apply { putString("response", result.toString()) }
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = throw UnsupportedOperationException()
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
}
