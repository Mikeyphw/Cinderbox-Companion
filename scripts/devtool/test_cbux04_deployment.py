"""Durable desired-state integration guards. Behavioral graph cases are in Kotlin tests."""
from pathlib import Path
import unittest
ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def read(path): return (ROOT / path).read_text()

class DurableDeployment(unittest.TestCase):
    def test_gesture_persisted_before_deployment(self):
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        stage = vm.split("private fun stageWorkspaceGesture", 1)[1].split("fun changeWorkspaceMembership", 1)[0]
        self.assertLess(stage.index("dataStore.stageDeployment"), stage.index("startDeploymentWorker()"))
        store = read("mods/ModDataStore.kt")
        stage = store.split("internal suspend fun stageDeployment", 1)[1].split("suspend fun setDeploymentAutomatic", 1)[0]
        for token in ("context.modDataStore.edit", "WorkspaceDeploymentPolicy.gesture", "state.deployment.scope == scope",
                      "prior.ids(state.profiles)", "prefs[DEPLOYMENT_KEY]", "UUID.randomUUID()"):
            self.assertIn(token, stage)

    def test_journal_completion_cannot_clear_newer_generation(self):
        store = read("mods/ModDataStore.kt")
        self.assertIn("selection(prefs).deployment?.token == deployment.token", store)
        reconcile = store.split("suspend fun reconcileWorkspaceProfileTransition", 1)[1].split("suspend fun recordInstalledProfileMods", 1)[0]
        self.assertIn('pending.optBoolean("settled", true)', reconcile)
        self.assertIn("latest?.token == completed.token", reconcile)
        self.assertLess(reconcile.index("if (same && completed != null)"), reconcile.index("prefs.remove(DEPLOYMENT_KEY)"))
        self.assertIn('pending.getString("before") -> Unit', reconcile)
        self.assertIn("scope == scope", reconcile)

    def test_manual_and_game_deferral_do_not_authorize_writes(self):
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        worker = vm.split("private fun startDeploymentWorker", 1)[1].split("suspend fun applyWorkspaceProfile", 1)[0]
        self.assertLess(worker.index("!draft.applyRequested"), worker.index("previewWorkspaceDeployment"))
        self.assertLess(worker.index("if (gameRunning)"), worker.index("applyWorkspaceProfile(review"))
        self.assertIn("Waiting for game to close", worker)
        self.assertIn("fileManager.verifiedInventoryScope() != draft.scope", worker)
        self.assertIn("fileManager.workspaceDeploymentScope()", worker)
        self.assertIn("fileManager.requireDirectMutationAllowed()", worker)

    def test_cached_difference_and_recovery_are_scope_bound(self):
        fm = read("mods/ModFileManager.kt")
        plan = fm.split("internal fun previewWorkspaceDeployment", 1)[1].split("private fun commitLoadout", 1)[0]
        for token in ("cachedDisplayInventory()", "displayBinding?.key == scope", "bindingFor(backend) == displayBinding",
                      "WorkspaceDeploymentPolicy.difference", "verifyMembershipGuards", "physicalProfileReview"):
            self.assertIn(token, plan)
        self.assertNotIn("profileInventoryReview(", plan)
        recover = fm.split("internal fun observeWorkspaceDeploymentInventory", 1)[1].split("fun hasInventoryInvalidation", 1)[0]
        self.assertEqual(2, recover.count("bindingFor(archiveBackend())?.key == scope"))

    def test_delete_deployed_profile_waits_for_confirmed_default(self):
        store = read("mods/ModDataStore.kt")
        stage = store.split("suspend fun stageActiveProfileDeletion", 1)[1].split("suspend fun setDeploymentAutomatic", 1)[0]
        self.assertIn("ProfileWorkspacePolicy.isDefault(it)", stage)
        self.assertIn("deleteProfileId = source.id", stage)
        self.assertNotIn("prefs[PROFILES_KEY] =", stage)
        reconcile = store.split("suspend fun reconcileWorkspaceProfileTransition", 1)[1].split("suspend fun recordInstalledProfileMods", 1)[0]
        self.assertIn("completed?.deleteProfileId?.takeIf { same }", reconcile)
        self.assertIn("profiles.filterNot { it.id == removed }", reconcile)

    def test_pending_status_and_prior_desired_undo_exposed(self):
        ui = read("ui/screens/LocalProfileControls.kt")
        for token in ("state.selectedProfileName", "Last fully deployed", "model::applyPendingDeployment",
                      "model::discardPendingDeployment", "model::undoDesiredDeployment", "model::setAutomaticDeployment"):
            self.assertIn(token, ui)
        model = read("mods/WorkspaceDeployment.kt")
        for field in ('"token"', '"scope"', '"desired"', '"undo"', '"apply"', '"rows"', '"reconcile"'):
            self.assertIn(field, model)
        store = read("mods/ModDataStore.kt")
        self.assertIn("if (!draft.requiresReconcile)", store)
        self.assertIn("state.deployment?.undo", store)

if __name__ == "__main__": unittest.main()
