"""Source-level CB-UX02 integration gates; Kotlin behaviors have separate JVM tests."""
from pathlib import Path
import unittest
MAIN = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def read(path): return (MAIN / path).read_text()

class MembershipContract(unittest.TestCase):
    def test_graph_and_scoped_preview_are_connected(self):
        graph = read("mods/RequiredDependencyGraph.kt")
        self.assertIn("ModDependencyPolicy.requirements", graph)
        self.assertIn("edge.isRequired", graph)
        self.assertIn("verifyMembershipGuards(plan, current, provider)", read("mods/ModFileManager.kt"))
        self.assertIn("PriorityQueue", graph)
        self.assertIn("disableOrder.asReversed()", graph)
        self.assertIn("ModCompatibility.atLeast", graph)
        fm = read("mods/ModFileManager.kt")
        self.assertIn("requiredGraph by lazy", fm)
        self.assertIn("RequiredDependencyGraph.plan(source, current, result.changes)", fm)
        self.assertIn("membershipUndoPlan", fm)
        self.assertIn("physicalWitness(physical) == plan.filesystemWitness", fm)

    def test_new_witness_does_not_change_old_recovery_format(self):
        tx = read("mods/ModBulkTransaction.kt")
        self.assertIn("PROFILE_MEMBERSHIP -> profileIdentity(directory, aggregate, scoped = true)", tx)
        self.assertIn("key == null && !scoped", tx)
        self.assertIn("profile-rename-v1", tx)
        self.assertIn("profile-membership-v1", tx)
        self.assertIn("previous.moves.asReversed()", tx)
        self.assertIn("review.kind.profileRename", tx)
        backend = read("fileaccess/PrivilegedFolderBackend.kt")
        self.assertIn("if (kind.profileRename)", backend)

    def test_pending_queue_is_not_the_transaction_receipt(self):
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        self.assertIn("dataStore.stageDeployment(scope, profileId, requests, mods)", vm)
        self.assertIn("now.token == draft.token", vm)
        self.assertIn("pendingMembership = deploymentOverlay", vm)
        self.assertIn("dataStore.failDeployment(draft.token", vm)
        store = read("mods/ModDataStore.kt")
        self.assertIn("latest?.token == completed.token", store)
        self.assertIn("prefs.remove(DEPLOYMENT_KEY)", store)
        self.assertIn("applyWorkspaceProfile(review, stopped = true)", vm)
        row = read("ui/screens/LocalModInlineRow.kt")
        self.assertIn("enabled = !duplicate && !toggleBusy", row)
        self.assertIn('if (state.membershipApplying) "Applying…" else "Pending deployment"', row)
        self.assertIn('Text("Retry")', row)
        self.assertIn("onToggle(requested)", row)
