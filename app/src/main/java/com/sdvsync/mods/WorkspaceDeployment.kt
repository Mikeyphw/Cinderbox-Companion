package com.sdvsync.mods

import com.sdvsync.mods.models.InstalledMod
import org.json.JSONObject
import org.json.JSONArray

/** Desired state is persisted independently of the last fully deployed profile. */
data class WorkspaceDesired(val profileId: String, val overrides: Map<String, Set<String>>) {
    fun ids(profiles: List<com.sdvsync.mods.models.ModProfile>): Set<String> =
        overrides[profileId] ?: AdvancedLoadoutPolicy.ids(profiles.single { it.id == profileId })
}

data class WorkspaceDeployment(val token: String, val scope: String, val desired: WorkspaceDesired,
    val undo: WorkspaceDesired, val applyRequested: Boolean, val error: String? = null, val requiresReconcile: Boolean = false, val rowErrors: Map<String, String> = emptyMap(), val deleteProfileId: String? = null) {
    fun encode(): String = JSONObject().put("token", token).put("scope", scope)
        .put("desired", encodeDesired(desired)).put("undo", encodeDesired(undo))
        .put("reconcile", requiresReconcile).put("deleteProfile", deleteProfileId ?: JSONObject.NULL).put("rows", JSONObject(rowErrors)).put("apply", applyRequested).put("error", error ?: JSONObject.NULL).toString()

    companion object {
        fun encodeDesired(value: WorkspaceDesired): JSONObject = JSONObject().put("profile", value.profileId)
            .put("overrides", JSONObject().apply {
                value.overrides.forEach { (id, ids) -> put(id, JSONArray(ids.sorted())) }
            })
        fun decodeDesired(value: JSONObject): WorkspaceDesired {
            val overrides = value.getJSONObject("overrides")
            return WorkspaceDesired(value.getString("profile"), overrides.keys().asSequence().associateWith { id ->
                val array = overrides.getJSONArray(id)
                (0 until array.length()).map { array.getString(it) }.toSet().also {
                    require(it.all(AdvancedLoadoutPolicy::validId))
                }
            })
        }
        fun decode(raw: String): WorkspaceDeployment = JSONObject(raw).let {
            WorkspaceDeployment(it.getString("token"), it.getString("scope"), decodeDesired(it.getJSONObject("desired")),
                decodeDesired(it.getJSONObject("undo")), it.getBoolean("apply"),
                if (it.isNull("error")) null else it.getString("error"), it.optBoolean("reconcile"), it.optJSONObject("rows")?.let { rows ->
                    rows.keys().asSequence().associateWith { id -> rows.getString(id) }
                }.orEmpty(), if (it.isNull("deleteProfile")) null else it.getString("deleteProfile"))
        }
    }
}

internal object WorkspaceDeploymentPolicy {
    /** Project logical membership first; preserve unresolved roots for repair. */
    fun gesture(mods: List<InstalledMod>, desired: Set<String>, requests: Map<String, Boolean>): Set<String> {
        val projected = mods.map { mod ->
            val enabled = AdvancedLoadoutPolicy.key(mod.manifest.uniqueID) in desired
            if (enabled == mod.enabled) mod else mod.copy(enabled = enabled,
                folderName = runCatching { ModTreePaths.membershipToggle(mod.folderName, enabled) }.getOrDefault(mod.folderName))
        }
        val graph = RequiredDependencyGraph(projected)
        val result = graph.resolve(requests)
        val disabled = requests.filterValues { !it }.keys
        val enabled = requests.filterValues { it }.keys
        return (desired - graph.dependentClosure(disabled) - result.changes.filterValues { !it }.keys) +
            enabled + result.changes.filterValues { it }.keys + result.unchangedPrerequisites
    }

    /** Resolve valid roots and only change differences. Failed disables must not be
     * interpreted as a successful deployment. Invalid roots remain in desired state. */
    fun difference(mods: List<InstalledMod>, desired: Set<String>,
        graph: RequiredDependencyGraph = RequiredDependencyGraph(mods)): RequiredDependencyGraph.Result {
        val enable = graph.resolve(desired.associateWith { true }, targetOnly = true)
        val effective = enable.changes.filterValues { it }.keys + enable.unchangedPrerequisites
        val actual = ProfileWorkspacePolicy.enabled(mods)
        // Do not disable an already loaded unresolved root or its installed requirements
        // simply because a different row was toggled. Report the invalid root instead.
        val preserved = graph.prerequisiteClosure(enable.errors.keys.intersect(actual)).intersect(actual)
        val disable = graph.resolve((actual - effective - preserved).associateWith { false })
        val safeDisables = disable.changes.filterKeys { it !in effective && it !in preserved }
        return RequiredDependencyGraph.Result(safeDisables + enable.changes,
            enable.errors + disable.errors, if (safeDisables.isEmpty() && enable.changes.isEmpty()) emptySet() else enable.unchangedPrerequisites,
            enable.warnings + disable.warnings, effective)
    }
}
