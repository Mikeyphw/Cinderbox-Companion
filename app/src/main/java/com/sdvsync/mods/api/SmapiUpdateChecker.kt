package com.sdvsync.mods.api

import com.sdvsync.util.JsonText

import com.sdvsync.logging.AppLogger
import com.sdvsync.mods.ModUpdatePolicy
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModUpdateInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Checks for mod updates via the SMAPI web API.
 * No authentication required.
 */
data class SmapiUpdateContext(val apiVersion: String? = null, val gameVersion: String? = null)
class SmapiRuntimeUnavailable : IllegalStateException(
    "SMAPI runtime version unavailable. Launch the game through SMAPI once, then check again.")

class SmapiUpdateChecker(private val httpClient: OkHttpClient) {
    companion object {
        private const val TAG = "SmapiUpdateChecker"
        private const val API_URL = "https://smapi.io/api/v4.0.0/mods"
    }

    /**
     * Check all installed mods for updates in a single batch request.
     * Returns a map of uniqueID -> ModUpdateInfo for mods with available updates.
     */
    suspend fun checkForUpdates(mods: List<InstalledMod>): Map<String, ModUpdateInfo> =
        checkDetailed(mods).updates

    /** Produces an explicit observation for every requested mod. */
    suspend fun checkDetailed(mods: List<InstalledMod>, updateContext: SmapiUpdateContext = SmapiUpdateContext()):
        com.sdvsync.mods.ModUpdateCheckResult = withContext(Dispatchers.IO) {
        val checked = System.currentTimeMillis()
        require(mods.size <= 10_000) { "Mod library exceeds update check limit" }
        val groups = mods.groupBy { runCatching { ModUpdatePolicy.normalizedId(it.manifest.uniqueID) }.getOrNull() }
        // Duplicates and malformed identities never poison the rest of a large library.
        val unique = groups.filter { (id, copies) -> id != null && copies.size == 1 }
            .values.map { it.single() }.filter { it.manifest.version.length in 1..80 }
        // SMAPI returns no suggestedUpdate without apiVersion, even when there is
        // a newer release. Do not overwrite prior observations with a misleading
        // successful all-unknown check.
        if (unique.isNotEmpty() && updateContext.apiVersion?.let { ModUpdatePolicy.compare(it,it) } == null)
            throw SmapiRuntimeUnavailable()
        val updates = linkedMapOf<String, ModUpdateInfo>()
        val observations = linkedMapOf<String, com.sdvsync.mods.ModUpdateObservation>()
        try {
            for (chunk in unique.chunked(128)) {
                val result = requestBatch(chunk, updateContext)
                updates.putAll(result.updates)
                observations.putAll(result.observations)
            }
            AppLogger.d(TAG, "Update check completed: ${unique.size} unique mods requested; ${updates.size} newer candidates")
            com.sdvsync.mods.ModUpdateCheckResult(updates, observations, checked)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            AppLogger.w(TAG, "SMAPI update lookup unavailable")
            throw IllegalStateException("SMAPI update lookup unavailable", e)
        }
    }

    private fun requestBatch(mods: List<InstalledMod>, runtime: SmapiUpdateContext): com.sdvsync.mods.ModUpdateCheckResult {
        val modsArray = JSONArray()
        for (mod in mods) {
            modsArray.put(JSONObject().apply {
                put("id", mod.manifest.uniqueID)
                put("installedVersion", mod.manifest.version)
                if (mod.manifest.updateKeys.isNotEmpty()) put("updateKeys", JSONArray(mod.manifest.updateKeys))
            })
        }
        val body = JSONObject().apply {
            put("mods", modsArray)
            put("includeExtendedMetadata", true)
            put("platform", "Android")
            runtime.apiVersion?.takeIf { ModUpdatePolicy.compare(it, it) != null }?.let { put("apiVersion", it) }
            runtime.gameVersion?.takeIf { ModUpdatePolicy.compare(it, it) != null }?.let { put("gameVersion", it) }
        }
        val request = Request.Builder().url(API_URL)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        val results = httpClient.newCall(request).execute().use { response ->
            check(response.isSuccessful) { "SMAPI HTTP response unsuccessful" }
            val source = requireNotNull(response.body).source()
            require(!source.request(8L * 1024 * 1024 + 1)) { "SMAPI response size limit" }
            JSONArray(JsonText.comments(source.readUtf8()))
        }
        return SmapiUpdateResponseParser.parse(mods, results, System.currentTimeMillis())
    }

    private fun buildSourceString(mod: InstalledMod): String {
        val nexusKey = mod.manifest.updateKeys.find { it.startsWith("Nexus:", ignoreCase = true) }
        return nexusKey ?: mod.manifest.updateKeys.firstOrNull() ?: ""
    }
}
