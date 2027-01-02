"""Inline local library and loader-independent mod-state source contracts."""
from pathlib import Path
import unittest
ROOT = Path(__file__).resolve().parents[2] / "app/src/main/java/com/sdvsync"
def read(p): return (ROOT / p).read_text()

class InlineLocalMods(unittest.TestCase):
    def test_both_lists_expand_without_navigation(self):
        for name in ("MyModsScreen", "ModManagerScreen"):
            screen = read(f"ui/screens/{name}.kt")
            self.assertIn("LocalModInlineRow(mod, localModRowPresentation", screen)
            self.assertIn("viewModel.toggleLocalRowExpansion(key, presentationScope)", screen)
            self.assertIn("onAdvanced = {", screen)
            self.assertIn("LocalModActionDialog(state, viewModel)", screen)
        row = read("ui/screens/LocalModInlineRow.kt")
        self.assertIn("val open = expanded", row)
        self.assertIn("onClick = if (selection) onSelect else onExpand", row)
        self.assertIn("TooltipBox(", row)
        self.assertIn("PlainTooltip { Text(label) }", row)
        self.assertIn("Icon(icon, label", row)
        self.assertNotIn("BorderStroke(", row)
    def test_actions_are_reviewed_and_bound_to_exact_version(self):
        vm = read("ui/viewmodels/ModManagerViewModel.kt")
        self.assertIn("fileManager.previewRemoval(action.mod.folderName, action.mod.manifest.uniqueID)", vm)
        self.assertIn("check(review.version == action.mod.manifest.version)", vm)
        self.assertIn("fileManager.createReviewedSnapshot(review, true)", vm)
        self.assertIn("fileManager.removeReviewed(review, true)", vm)
        self.assertIn("if (!stopped || action.busy", vm)
    def test_loader_is_filtered_in_all_dependency_engines(self):
        for name in ("ModCompatibility", "ModHealth", "ModRequirementsAssessor",
                     "ModDependencyPlanner", "AdvancedLoadoutPolicy", "AdvancedUpdatePolicy"):
            s = read(f"mods/{name}.kt")
            # The shared requirements helper applies both loader exclusions.
            if "ModDependencyPolicy.requirements(" not in s:
                self.assertIn("ModDependencyPolicy.dependencies(", s)
                self.assertIn("ModDependencyPolicy.contentPackFor(", s)
        policy = read("mods/ModDependencyPolicy.kt")
        self.assertIn('setOf("smapi", "pathoschild.smapi")', policy)
        self.assertIn("dependencies(manifest) +", policy)
        self.assertIn("contentPackFor(manifest)?.let", policy)
        self.assertNotIn("startsWith", policy)
        self.assertNotIn("Requires SMAPI ", read("mods/ModCompatibility.kt"))
        self.assertNotIn('RequirementFinding("Minimum SMAPI"', read("mods/ModRequirementsAssessor.kt"))
        self.assertIn('RequirementFinding("SMAPI runtime"', read("mods/ModRequirementsAssessor.kt"))

if __name__ == "__main__": unittest.main()
