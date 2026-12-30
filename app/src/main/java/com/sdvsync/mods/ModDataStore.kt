package com.sdvsync.mods

import com.sdvsync.util.JsonText

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.sdvsync.logging.AppLogger
import com.sdvsync.mods.api.NexusCatalogFilters
import com.sdvsync.mods.api.NexusCatalogSort
import com.sdvsync.mods.models.AssociatedMod
import com.sdvsync.mods.models.ModProfile
import com.sdvsync.mods.profile.PortableProfileCodec
import com.sdvsync.mods.models.ModUpdateInfo
import com.sdvsync.mods.ModUpdatePolicy
import com.sdvsync.mods.models.SaveModAssociation
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

private val Context.modDataStore by preferencesDataStore(name = "mod_data")

/**
 * Persistent storage for mod-related data.
 * API key stored in EncryptedSharedPreferences, other data in DataStore.
 */
class ModDataStore(private val context: Context) {

    companion object {
        private const val TAG = "ModDataStore"
        private val UPDATE_CACHE_KEY = stringPreferencesKey("update_cache")
        private val LAST_UPDATE_CHECK_KEY = longPreferencesKey("last_update_check")
        private val UPDATE_OBSERVATION_KEY = stringPreferencesKey("m25_update_observations_v1")
        private val IGNORED_UPDATE_VERSIONS_KEY = stringPreferencesKey("ignored_update_versions")
        private val MOD_METADATA_KEY = stringPreferencesKey("mod_metadata")
        private val PROFILES_KEY = stringPreferencesKey("mod_profiles")
        private val ACTIVE_PROFILE_KEY = stringPreferencesKey("active_mod_profile_v1")
        private val DEFAULT_SEEDED_KEY = stringPreferencesKey("default_profile_seeded_v1")
        private val PROFILE_INTENT_KEY = stringPreferencesKey("profile_transition_v1")
        private val SAVE_PROFILE_KEY = stringPreferencesKey("cbmod14_save_profiles_v1")
        private val NEX_R1_FILTERS_KEY = stringPreferencesKey("nex_r1_catalog_filters")
        private val SAVE_MOD_ASSOCIATIONS_KEY = stringPreferencesKey("save_mod_associations")

        private const val ENCRYPTED_PREFS_NAME = "mod_encrypted_prefs"
        private const val KEY_NEXUS_API_KEY = "nexus_api_key"
    }

    private val encryptedPrefs by lazy {
        try {
            val masterKey = MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context,
                ENCRYPTED_PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            AppLogger.e(TAG, "Failed to create EncryptedSharedPreferences", e)
            null
        }
    }

    // ── API Key ─────────────────────────────────────────────────────────

    fun getNexusApiKey(): String? = encryptedPrefs?.getString(KEY_NEXUS_API_KEY, null)

    fun setNexusApiKey(key: String?) {
        encryptedPrefs?.edit()?.apply {
            if (key != null) {
                putString(KEY_NEXUS_API_KEY, key)
            } else {
                remove(KEY_NEXUS_API_KEY)
            }
            apply()
        }
    }

    /** Non-sensitive catalog preferences only; API secrets remain encrypted elsewhere. */
    suspend fun getNexusCatalogFilters(): NexusCatalogFilters = context.modDataStore.data
        .map { prefs ->
            runCatching {
                val obj = JSONObject(JsonText.comments(prefs[NEX_R1_FILTERS_KEY] ?: "{}"))
                NexusCatalogFilters(
                    categoryName = obj.optString("category", ""),
                    includeTag = obj.optString("include_tag", ""),
                    excludeTag = obj.optString("exclude_tag", ""),
                    updatedWithinDays = obj.optInt("updated_days", 0),
                    minDownloads = obj.optInt("min_downloads", 0),
                    minEndorsements = obj.optInt("min_endorsements", 0),
                    sort = NexusCatalogSort.entries.firstOrNull { it.name == obj.optString("sort") }
                        ?: NexusCatalogSort.ENDORSEMENTS
                ).normalized()
            }.getOrDefault(NexusCatalogFilters())
        }.first()

    suspend fun setNexusCatalogFilters(filters: NexusCatalogFilters) {
        val f = filters.normalized()
        val raw = JSONObject()
            .put("category", f.categoryName).put("include_tag", f.includeTag)
            .put("exclude_tag", f.excludeTag).put("updated_days", f.updatedWithinDays)
            .put("min_downloads", f.minDownloads).put("min_endorsements", f.minEndorsements)
            .put("sort", f.sort.name).toString()
        context.modDataStore.edit { prefs -> prefs[NEX_R1_FILTERS_KEY] = raw }
    }

    // ── Update Cache ────────────────────────────────────────────────────

    suspend fun getUpdateCache(): Map<String, ModUpdateInfo> = context.modDataStore.data
        .map { prefs ->
            prefs[UPDATE_CACHE_KEY]?.let { parseUpdateCache(it) } ?: emptyMap()
        }
        .first()

    suspend fun setUpdateCache(updates: Map<String, ModUpdateInfo>) {
        context.modDataStore.edit { prefs ->
            prefs[UPDATE_CACHE_KEY] = serializeUpdateCache(updates)
            prefs[LAST_UPDATE_CHECK_KEY] = System.currentTimeMillis()
        }
    }

    /** Fails closed on invalid stored observations; a failure never erases cached state. */
    suspend fun getUpdateObservations(): Map<String, ModUpdateObservation> =
        context.modDataStore.data.map { prefs ->
            prefs[UPDATE_OBSERVATION_KEY]?.let { ModUpdateObservationCodec.decode(it) }
                ?: emptyMap()
        }.first()

    /** Cache, observations and successful timestamp advance in one DataStore edit. */
    suspend fun setUpdateSnapshot(snapshot: ModUpdateCheckResult) {
        require(snapshot.checkedAtMs > 0L) { "Invalid update check timestamp" }
        val encoded = ModUpdateObservationCodec.encode(snapshot.observations)
        val cache = serializeUpdateCache(snapshot.updates)
        context.modDataStore.edit { prefs ->
            prefs[UPDATE_CACHE_KEY] = cache
            prefs[UPDATE_OBSERVATION_KEY] = encoded
            prefs[LAST_UPDATE_CHECK_KEY] = snapshot.checkedAtMs
        }
    }

    suspend fun getLastUpdateCheck(): Long = context.modDataStore.data
        .map { prefs -> prefs[LAST_UPDATE_CHECK_KEY] ?: 0L }
        .first()

    /** Atomic version-specific ignore preference. Never changes installed files. */
    suspend fun ignoredUpdateVersions(): Map<String, String> = context.modDataStore.data
        .map { prefs -> parseIgnoredUpdates(prefs[IGNORED_UPDATE_VERSIONS_KEY]) }
        .first()

    suspend fun setIgnoredUpdateVersion(uniqueID: String, version: String?) {
        val key = ModUpdatePolicy.normalizedId(uniqueID)
        require(key.length <= 128 && key.isNotBlank())
        if (version != null) ModUpdatePolicy.checkedCandidateVersion(version)
        context.modDataStore.edit { prefs ->
            val existing = parseIgnoredUpdates(prefs[IGNORED_UPDATE_VERSIONS_KEY]).toMutableMap()
            if (version == null) existing.remove(key) else existing[key] = version
            require(existing.size <= 512) { "Too many ignored update preferences" }
            val json = JSONObject()
            existing.toSortedMap().forEach { (id, candidate) -> json.put(id, candidate) }
            prefs[IGNORED_UPDATE_VERSIONS_KEY] = json.toString()
        }
    }

    /** Invalid ignore metadata must not be silently replaced with an empty list. */
    private fun parseIgnoredUpdates(raw: String?): Map<String, String> {
        if (raw == null) return emptyMap()
        require(raw.length <= 65536) { "Ignored update metadata is too large" }
        val objectValue = JSONObject(JsonText.comments(raw))
        require(objectValue.length() <= 512) { "Too many ignored updates" }
        val output = linkedMapOf<String, String>()
        val keys = objectValue.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = objectValue.get(key)
            require(value is String) { "Invalid candidate version type" }
            val id = ModUpdatePolicy.normalizedId(key)
            ModUpdatePolicy.checkedCandidateVersion(value)
            require(output.put(id, value) == null) { "Duplicate ignored update ID" }
        }
        return output
    }

    // ── Mod Metadata (install source, timestamps) ───────────────────────

    suspend fun getModMetadata(uniqueId: String): ModMetadata? {
        val all = getAllModMetadata()
        return all[uniqueId]
    }

    suspend fun setModMetadata(uniqueId: String, metadata: ModMetadata) {
        val all = getAllModMetadata().toMutableMap()
        all[uniqueId] = metadata
        context.modDataStore.edit { prefs ->
            prefs[MOD_METADATA_KEY] = serializeMetadata(all)
        }
    }

    suspend fun removeModMetadata(uniqueId: String) {
        val all = getAllModMetadata().toMutableMap()
        all.remove(uniqueId)
        context.modDataStore.edit { prefs ->
            prefs[MOD_METADATA_KEY] = serializeMetadata(all)
        }
    }

    val modMetadata = context.modDataStore.data
        .map { it[MOD_METADATA_KEY] }
        .distinctUntilChanged()
        .map { raw -> raw?.let(::parseMetadata) ?: emptyMap() }

    suspend fun getAllModMetadata(): Map<String, ModMetadata> = modMetadata.first()

    // ── M25-01 versioned, fail-closed mod profiles ──────────────────
    data class ProfileSelection(val profiles: List<ModProfile>, val activeId: String, val pending: Boolean, val seeded: Boolean)

    private fun decodedProfiles(prefs: Preferences): List<ModProfile> =
        prefs[PROFILES_KEY]?.let(PortableProfileCodec::decodeStored) ?: emptyList()

    private fun selection(prefs: Preferences): ProfileSelection {
        val profiles = decodedProfiles(prefs)
        val default = profiles.firstOrNull { ProfileWorkspacePolicy.isDefault(it) }
            ?: ProfileWorkspacePolicy.defaultProfile()
        val all = listOf(default) + profiles.filter { it.id != default.id }
        val active = all.singleOrNull { it.id == prefs[ACTIVE_PROFILE_KEY] } ?: default
        return ProfileSelection(all, active.id, prefs[PROFILE_INTENT_KEY] != null, prefs[DEFAULT_SEEDED_KEY] == "yes")
    }

    val profileSelection = context.modDataStore.data.map(::selection)

    /** Bootstrap without touching the Mods tree. Seed once from a readable inventory, never from a failed scan. */
    suspend fun ensureDefaultProfile(enabled: Set<String>? = null): ProfileSelection {
        val prefs = context.modDataStore.edit { values ->
            val old = decodedProfiles(values)
            val existing = old.firstOrNull { ProfileWorkspacePolicy.isDefault(it) }
            var default = existing ?: ProfileWorkspacePolicy.defaultProfile()
            if (existing != null && values[DEFAULT_SEEDED_KEY] == null) {
                values[DEFAULT_SEEDED_KEY] = "yes" // preserve preexisting user Default
            }
            if (enabled != null && values[DEFAULT_SEEDED_KEY] != "yes" && enabled.all(AdvancedLoadoutPolicy::validId)) {
                default = default.copy(enabledModIds = enabled)
                values[DEFAULT_SEEDED_KEY] = "yes"
            }
            // Persist a placeholder before storage is accessible, with a separate seed marker.
            default = default.copy(name = "Default", isProtected = true)
            if (existing == null || existing != default)
                values[PROFILES_KEY] = PortableProfileCodec.encodeStored(listOf(default) + old.filter { it.id != default.id })
            if (values[DEFAULT_SEEDED_KEY] == null) values[DEFAULT_SEEDED_KEY] = "pending"
            if (values[ACTIVE_PROFILE_KEY] == null) values[ACTIVE_PROFILE_KEY] = default.id
        }
        return selection(prefs)
    }

    suspend fun getProfiles(): List<ModProfile> = ensureDefaultProfile().profiles

    suspend fun renameWorkspaceProfile(source: ModProfile, title: String) {
        val name = PortableProfileCodec.checkedName(title)
        context.modDataStore.edit { prefs ->
            check(prefs[PROFILE_INTENT_KEY] == null)
            val profiles = decodedProfiles(prefs)
            require(profiles.singleOrNull { it.id == source.id } == source)
            require(!source.isProtected && !ProfileWorkspacePolicy.isDefault(source) && !name.equals("Default", true))
            require(profiles.none { it.id != source.id && it.name.equals(name, true) })
            prefs[PROFILES_KEY] = PortableProfileCodec.encodeStored(profiles.map {
                if (it.id == source.id) it.copy(name = name, modifiedAt = System.currentTimeMillis()) else it
            })
        }
    }

    /** Persist intent before the folder transaction; selection advances only after verified postimage. */
    suspend fun beginWorkspaceProfileTransition(source: ModProfile, target: ModProfile, before: String, after: String) {
        context.modDataStore.edit { prefs ->
            check(prefs[PROFILE_INTENT_KEY] == null) { "Resolve interrupted profile selection first" }
            require(decodedProfiles(prefs).singleOrNull { it.id == source.id } == source) { "Profile changed; review again" }
            require(target.id == source.id && target.name == source.name && target.isProtected == source.isProtected)
            val encoded = PortableProfileCodec.encodeStored(listOf(target))
            require(listOf(before, after).all { it.matches(Regex("[0-9a-f]{64}")) })
            prefs[PROFILE_INTENT_KEY] = JSONObject().put("source", PortableProfileCodec.encodeStored(listOf(source)))
                .put("target", encoded).put("before", before).put("after", after).toString()
        }
    }

    /** Called only with fresh strict inventory after provider-bound filesystem recovery. */
    suspend fun reconcileWorkspaceProfileTransition(fingerprint: String) {
        context.modDataStore.edit { prefs ->
            val raw = prefs[PROFILE_INTENT_KEY] ?: return@edit
            val pending = JSONObject(JsonText.comments(raw))
            val source = PortableProfileCodec.decodeStored(pending.getString("source")).single()
            val target = PortableProfileCodec.decodeStored(pending.getString("target")).single()
            val profiles = decodedProfiles(prefs)
            check(profiles.singleOrNull { it.id == source.id } == source) { "Pending profile changed; inspect recovery" }
            when (fingerprint) {
                pending.getString("after") -> {
                    prefs[PROFILES_KEY] = PortableProfileCodec.encodeStored(profiles.map { if (it.id == target.id) target else it })
                    prefs[ACTIVE_PROFILE_KEY] = target.id
                    prefs[DEFAULT_SEEDED_KEY] = "yes"
                }
                pending.getString("before") -> Unit // files were rolled back; retain previous active profile
                else -> error("Profile transition inventory changed; inspect recovery")
            }
            prefs.remove(PROFILE_INTENT_KEY)
        }
    }

    /** New installations are already filesystem-verified. Persist their observed membership only. */
    suspend fun recordInstalledProfileMods(mods: List<com.sdvsync.mods.models.InstalledMod>) {
        ensureDefaultProfile()
        context.modDataStore.edit { prefs ->
            check(prefs[PROFILE_INTENT_KEY] == null) { "Pending profile transition" }
            val state = selection(prefs)
            val profile = state.profiles.single { it.id == state.activeId }
            val ids = profile.enabledModIds.toMutableSet()
            mods.forEach { mod ->
                val id = PortableProfileCodec.canonicalId(mod.manifest.uniqueID)
                if (mod.enabled) ids.add(id) else ids.remove(id)
            }
            prefs[PROFILES_KEY] = PortableProfileCodec.encodeStored(decodedProfiles(prefs).map {
                if (it.id == profile.id) it.copy(enabledModIds = ids, modifiedAt = System.currentTimeMillis()) else it
            })
        }
    }

    /** Only same-scope observed external differences may reach the active profile.
     * A pending transition or changed selection/profile wins over a stale observation. */
    internal suspend fun reconcileExternalInventory(expected: ProfileSelection,
        before: List<com.sdvsync.mods.models.InstalledMod>, after: List<com.sdvsync.mods.models.InstalledMod>) {
        if (expected.pending || !expected.seeded) return
        val prior = expected.profiles.single { it.id == expected.activeId }
        val desired = AdvancedLoadoutPolicy.ids(prior)
        val updated = InventoryIndexPolicy.externalMembership(before, after, desired)
        if (updated == desired) return
        context.modDataStore.edit { prefs ->
            val current = selection(prefs)
            if (current.pending || !current.seeded || current.activeId != expected.activeId ||
                current.profiles.singleOrNull { it.id == prior.id } != prior) return@edit
            prefs[PROFILES_KEY] = PortableProfileCodec.encodeStored(decodedProfiles(prefs).map {
                if (it.id == prior.id) it.copy(enabledModIds = updated, modifiedAt = System.currentTimeMillis()) else it
            })
        }
    }

    /** Entire read/modify/write is one DataStore edit. Invalid old data is never erased. */
    suspend fun saveProfile(profile: ModProfile) {
        context.modDataStore.edit { prefs ->
            val profiles = prefs[PROFILES_KEY]?.let {
                PortableProfileCodec.decodeStored(it)
            }?.toMutableList() ?: mutableListOf()
            check(prefs[PROFILE_INTENT_KEY] == null) { "Pending profile transition" }
            val name = PortableProfileCodec.checkedName(profile.name)
            require(!name.equals("Default", true) || profiles.any { it.id == profile.id && ProfileWorkspacePolicy.isDefault(it) })
            require(profiles.none { it.id != profile.id && it.name.equals(name, ignoreCase = true) }) {
                "Another profile already has this name"
            }
            val index = profiles.indexOfFirst { it.id == profile.id }
            if (index >= 0) {
                require(!profiles[index].isProtected || profiles[index] == profile) {
                    "Protected profile cannot be edited"
                }
                profiles[index] = profile.copy(name = name)
            } else {
                profiles.add(profile.copy(name = name))
            }
            prefs[PROFILES_KEY] = PortableProfileCodec.encodeStored(profiles)
        }
    }

    suspend fun deleteProfile(name: String) {
        context.modDataStore.edit { prefs ->
            val profiles = prefs[PROFILES_KEY]?.let {
                PortableProfileCodec.decodeStored(it)
            } ?: emptyList()
            val selected = profiles.firstOrNull { it.name.equals(name, ignoreCase = true) }
                ?: return@edit
            require(!selected.isProtected && !ProfileWorkspacePolicy.isDefault(selected) && selected.id != prefs[ACTIVE_PROFILE_KEY]) { "Switch away from the active profile before deleting it" }
            check(prefs[PROFILE_INTENT_KEY] == null)
            prefs[PROFILES_KEY] = PortableProfileCodec.encodeStored(
                profiles.filter { it.id != selected.id }
            )
        }
    }

    /** Reviewed metadata edits compare the complete stored record in the same atomic edit. */
    suspend fun editReviewedProfile(source: ModProfile, replacement: ModProfile?) {
        context.modDataStore.edit { prefs ->
            val profiles = prefs[PROFILES_KEY]?.let(PortableProfileCodec::decodeStored) ?: emptyList()
            require(profiles.singleOrNull { it.id == source.id } == source) { "Profile changed; review again" }
            require(!source.isProtected && !ProfileWorkspacePolicy.isDefault(source)) { "Protected profile cannot be changed" }
            check(prefs[PROFILE_INTENT_KEY] == null)
            if (replacement == null) require(source.id != prefs[ACTIVE_PROFILE_KEY]) { "Switch away before deleting the active profile" }
            if (replacement != null) {
                require(replacement.id == source.id && replacement.name == source.name &&
                    replacement.enabledModIds == source.enabledModIds && !replacement.isProtected)
            }
            prefs[PROFILES_KEY] = PortableProfileCodec.encodeStored(profiles.mapNotNull {
                if (it.id == source.id) replacement else it
            })
        }
    }

    /** Metadata only; a copied identity never overwrites its source or an existing name. */
    suspend fun duplicateProfile(source: ModProfile, copy: ModProfile) {
        context.modDataStore.edit { prefs ->
            val profiles = prefs[PROFILES_KEY]?.let(PortableProfileCodec::decodeStored) ?: emptyList()
            require(profiles.singleOrNull { it.id == source.id } == source) { "Source profile changed; review again" }
            check(prefs[PROFILE_INTENT_KEY] == null)
            require(copy.id != source.id && !copy.isProtected && !copy.name.equals("Default", true) && profiles.none { it.id == copy.id ||
                it.name.equals(copy.name, true) }) { "Choose a new profile name" }
            prefs[PROFILES_KEY] = PortableProfileCodec.encodeStored(profiles + copy)
        }
    }

    private fun decodeSaveProfiles(raw: String?): Map<String, String> {
        if (raw == null) return emptyMap()
        require(raw.length <= 262144)
        val json = JSONObject(JsonText.comments(raw))
        require(json.length() <= 512)
        return json.keys().asSequence().associateWith { save ->
            require(AdvancedLoadoutPolicy.validSaveName(save))
            val id = json.get(save)
            require(id is String && java.util.UUID.fromString(id).toString() == id)
            id
        }
    }

    suspend fun saveProfileBindings(): Map<String, String> = context.modDataStore.data
        .map { decodeSaveProfiles(it[SAVE_PROFILE_KEY]) }.first()

    /** A save link is a stable local UUID reference, not an apply or launch command. */
    suspend fun bindSaveProfile(save: String, profile: ModProfile?) {
        require(AdvancedLoadoutPolicy.validSaveName(save))
        context.modDataStore.edit { prefs ->
            val bindings = decodeSaveProfiles(prefs[SAVE_PROFILE_KEY]).toMutableMap()
            if (profile == null) bindings.remove(save) else {
                val profiles = prefs[PROFILES_KEY]?.let(PortableProfileCodec::decodeStored) ?: emptyList()
                require(profiles.singleOrNull { it.id == profile.id } == profile) { "Profile changed; review again" }
                bindings[save] = profile.id
            }
            require(bindings.size <= 512)
            prefs[SAVE_PROFILE_KEY] = JSONObject(bindings).toString()
        }
    }

    // ── Save Mod Associations ──────────────────────────────────────────

    suspend fun getSaveModAssociation(saveFolderName: String): SaveModAssociation? = context.modDataStore.data
        .map { prefs ->
            prefs[SAVE_MOD_ASSOCIATIONS_KEY]?.let { parseAssociations(it) }?.get(saveFolderName)
        }
        .first()

    suspend fun setSaveModAssociation(association: SaveModAssociation) {
        val all = getAllAssociations().toMutableMap()
        all[association.saveFolderName] = association
        context.modDataStore.edit { prefs ->
            prefs[SAVE_MOD_ASSOCIATIONS_KEY] = serializeAssociations(all)
        }
    }

    suspend fun deleteSaveModAssociation(saveFolderName: String) {
        val all = getAllAssociations().toMutableMap()
        all.remove(saveFolderName)
        context.modDataStore.edit { prefs ->
            prefs[SAVE_MOD_ASSOCIATIONS_KEY] = serializeAssociations(all)
        }
    }

    private suspend fun getAllAssociations(): Map<String, SaveModAssociation> = context.modDataStore.data
        .map { prefs ->
            prefs[SAVE_MOD_ASSOCIATIONS_KEY]?.let { parseAssociations(it) } ?: emptyMap()
        }
        .first()

    private fun serializeAssociations(associations: Map<String, SaveModAssociation>): String {
        val obj = JSONObject()
        associations.forEach { (saveName, assoc) ->
            val modsArray = JSONArray()
            assoc.enabledMods.forEach { mod ->
                modsArray.put(
                    JSONObject().apply {
                        put("uniqueID", mod.uniqueID)
                        put("name", mod.name)
                        put("version", mod.version)
                    }
                )
            }
            obj.put(
                saveName,
                JSONObject().apply {
                    put("capturedAt", assoc.capturedAt)
                    put("mods", modsArray)
                }
            )
        }
        return obj.toString()
    }

    private fun parseAssociations(json: String): Map<String, SaveModAssociation> = try {
        val obj = JSONObject(JsonText.comments(json))
        val result = mutableMapOf<String, SaveModAssociation>()
        obj.keys().forEach { saveName ->
            val item = obj.getJSONObject(saveName)
            val modsArray = item.getJSONArray("mods")
            val mods = (0 until modsArray.length()).map { i ->
                val modObj = modsArray.getJSONObject(i)
                AssociatedMod(
                    uniqueID = modObj.getString("uniqueID"),
                    name = modObj.getString("name"),
                    version = modObj.getString("version")
                )
            }.toSet()
            result[saveName] = SaveModAssociation(
                saveFolderName = saveName,
                enabledMods = mods,
                capturedAt = item.optLong("capturedAt", 0)
            )
        }
        result
    } catch (e: Exception) {
        AppLogger.e(TAG, "Failed to parse save mod associations", e)
        emptyMap()
    }

    // ── Serialization ───────────────────────────────────────────────────

    private fun serializeUpdateCache(updates: Map<String, ModUpdateInfo>): String {
        val obj = JSONObject()
        updates.forEach { (id, info) ->
            obj.put(
                id,
                JSONObject().apply {
                    put("uniqueID", info.uniqueID)
                    put("installedVersion", info.installedVersion)
                    put("latestVersion", info.latestVersion)
                    put("updateUrl", info.updateUrl ?: JSONObject.NULL)
                    put("source", info.source)
                    put("changelogHtml", info.changelogHtml ?: JSONObject.NULL)
                }
            )
        }
        return obj.toString()
    }

    private fun parseUpdateCache(json: String): Map<String, ModUpdateInfo> = try {
        val obj = JSONObject(JsonText.comments(json))
        val result = mutableMapOf<String, ModUpdateInfo>()
        obj.keys().forEach { key ->
            val item = obj.getJSONObject(key)
            result[key] = ModUpdateInfo(
                uniqueID = item.getString("uniqueID"),
                installedVersion = item.getString("installedVersion"),
                latestVersion = item.getString("latestVersion"),
                updateUrl = item.optString("updateUrl").takeIf { it != "null" && it.isNotBlank() },
                source = item.getString("source"),
                changelogHtml = item.optString("changelogHtml").takeIf { it != "null" && it.isNotBlank() }
            )
        }
        result
    } catch (e: Exception) {
        AppLogger.e(TAG, "Failed to parse update cache", e)
        emptyMap()
    }

    private fun serializeMetadata(metadata: Map<String, ModMetadata>): String {
        val obj = JSONObject()
        metadata.forEach { (id, meta) ->
            obj.put(
                id,
                JSONObject().apply {
                    put("installedFrom", meta.installedFrom ?: JSONObject.NULL)
                    put("installedAt", meta.installedAt)
                }
            )
        }
        return obj.toString()
    }

    private fun parseMetadata(json: String): Map<String, ModMetadata> = try {
        val obj = JSONObject(JsonText.comments(json))
        val result = mutableMapOf<String, ModMetadata>()
        obj.keys().forEach { key ->
            val item = obj.getJSONObject(key)
            result[key] = ModMetadata(
                installedFrom = item.optString("installedFrom").takeIf { it != "null" && it.isNotBlank() },
                installedAt = item.optLong("installedAt", 0)
            )
        }
        result
    } catch (e: Exception) {
        AppLogger.e(TAG, "Failed to parse mod metadata", e)
        emptyMap()
    }
}

data class ModMetadata(val installedFrom: String? = null, val installedAt: Long = 0)
