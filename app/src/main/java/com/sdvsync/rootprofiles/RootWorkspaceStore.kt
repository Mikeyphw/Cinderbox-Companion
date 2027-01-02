package com.sdvsync.rootprofiles

import android.content.Context
import com.sdvsync.mods.AdvancedLoadoutPolicy
import com.sdvsync.mods.RequiredDependencyGraph
import com.sdvsync.mods.models.InstalledMod
import com.sdvsync.mods.models.ModProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Root membership is independent of stock folder state. The existing profile
 * names and identities are reused, so external dot toggles cannot overwrite
 * a root selection and turning root mode off restores the stock workspace. */
data class RootWorkspaceSelection(
    val enabled: Boolean = false,
    val selectedId: String? = null,
    val membership: Map<String, Set<String>> = emptyMap(),
    val nativeActivation: Boolean = false
) {
    fun profile(profiles: List<ModProfile>): ModProfile? =
        profiles.singleOrNull { it.id == selectedId }?.let { p ->
            p.copy(enabledModIds = membership[p.id] ?: AdvancedLoadoutPolicy.ids(p))
        }
}

internal object RootWorkspacePolicy {
    fun select(state: RootWorkspaceSelection, profile: ModProfile, inventory: List<InstalledMod>): RootWorkspaceSelection {
        val ids = state.membership[profile.id] ?: AdvancedLoadoutPolicy.ids(profile)
        return state.copy(selectedId = profile.id, membership = state.membership +
            (profile.id to RequiredDependencyGraph(inventory).prerequisiteClosure(ids)))
    }

    fun edit(state: RootWorkspaceSelection, profile: ModProfile, inventory: List<InstalledMod>,
             requests: Map<String, Boolean>): RootWorkspaceSelection {
        val eligible = inventory.groupBy { AdvancedLoadoutPolicy.key(it.manifest.uniqueID) }
        require(requests.keys.all { eligible[it]?.size == 1 }) { "Missing or duplicate mod" }
        val current = state.membership[profile.id] ?: AdvancedLoadoutPolicy.ids(profile)
        val graph = RequiredDependencyGraph(inventory)
        val disabled = graph.dependentClosure(requests.filterValues { !it }.keys)
        val enabled = graph.prerequisiteClosure(requests.filterValues { it }.keys)
        require(enabled.intersect(disabled).isEmpty()) { "Conflicting dependency selection" }
        if (enabled.isNotEmpty()) {
            // Check the dependency closure and paths of newly enabled mods;
            // disabling remains possible when an existing provider is missing.
            RootProfilePlan.from(profile.copy(enabledModIds = enabled), inventory)
        }
        return state.copy(membership = state.membership + (profile.id to ((current - disabled) + enabled)))
    }
}

/** One serialized, app-private metadata record. Never stores root commands. */
internal object RootWorkspaceStore {
    private var flow: MutableStateFlow<RootWorkspaceSelection>? = null
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("root_workspace_v1", Context.MODE_PRIVATE)

    @Synchronized fun observe(context: Context): StateFlow<RootWorkspaceSelection> =
        flow ?: MutableStateFlow(decode(prefs(context).getString("selection", null))).also { flow = it }

    @Synchronized fun update(context: Context, change: (RootWorkspaceSelection) -> RootWorkspaceSelection) {
        val state = observe(context).value
        val next = change(state)
        val json = JSONObject().put("enabled", next.enabled).put("selected", next.selectedId ?: "")
            .put("nativeActivation", next.nativeActivation)
        val members = JSONObject()
        next.membership.forEach { (id, ids) -> members.put(id, JSONArray(ids.sorted())) }
        json.put("members", members)
        check(prefs(context).edit().putString("selection", json.toString()).commit()) { "Could not save root profile" }
        requireNotNull(flow).value = next
    }

    private fun decode(raw: String?): RootWorkspaceSelection {
        if (raw == null) return RootWorkspaceSelection()
        // Corrupt preference fails to stock mode, never performs a root action.
        return runCatching {
            val obj = JSONObject(raw)
            val members = obj.getJSONObject("members")
            val map = members.keys().asSequence().associateWith { id ->
                require(AdvancedLoadoutPolicy.validId(id))
                val arr = members.getJSONArray(id)
                (0 until arr.length()).map { arr.getString(it).also { key -> require(AdvancedLoadoutPolicy.validId(key)) } }.toSet()
            }
            RootWorkspaceSelection(obj.getBoolean("enabled"), obj.getString("selected").takeIf { it.isNotBlank() }, map,
                obj.optBoolean("nativeActivation", false))
        }.getOrDefault(RootWorkspaceSelection())
    }
}
