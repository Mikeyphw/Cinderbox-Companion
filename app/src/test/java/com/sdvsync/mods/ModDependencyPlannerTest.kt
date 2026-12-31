package com.sdvsync.mods

import com.sdvsync.mods.models.ContentPackFor
import com.sdvsync.mods.models.ModDependency
import com.sdvsync.mods.models.ModManifest
import org.junit.Assert.*
import org.junit.Test

class ModDependencyPlannerTest {
    private fun manifest(id: String, version: String = "1.0", deps: List<ModDependency> = emptyList(),
                         cpf: ContentPackFor? = null, keys: List<String> = emptyList()) =
        ModManifest(id, "Fixture", version, id, "", dependencies = deps, contentPackFor = cpf, updateKeys = keys)
    private fun entry(manifest: ModManifest, enabled: Boolean = true, path: String = "Mods/" + manifest.uniqueID) =
        ModHealthEntry(path, manifest, enabled)
    private fun report(vararg entries: ModHealthEntry, complete: Boolean = true) =
        ModHealthReport("/Mods", entries.toList(), emptyList(), entries.size, complete, 0)

    @Test fun loaderVersionsNeverCreateDependencyNodes() {
        val root = manifest("Root", deps = listOf(ModDependency("SmApI", "999.0"),
            ModDependency("SMAPI.OtherMod")), cpf = ContentPackFor("Pathoschild.SMAPI", "999.0"))
            .copy(minimumApiVersion = "999.0")
        val plan = ModDependencyPlanner.plan(report(), listOf(root))
        assertEquals(listOf("smapi.othermod"), plan.ordered.map { it.id })
        assertEquals(DependencyStatus.MISSING, plan.ordered.single().status)
    }

    @Test fun transitiveDependenciesPrecedeDependentsAndCombineMinimumVersions() {
        val root = manifest("Content.Root", deps = listOf(ModDependency("Framework.A", "2.0"),
            ModDependency("provider.b", "2.0"), ModDependency("Optional.Extra", isRequired = false)))
        val a = manifest("Framework.A", "1.0", listOf(ModDependency("Provider.B", "3.0")), keys = listOf("Nexus:123"))
        val plan = ModDependencyPlanner.plan(report(entry(a)), listOf(root))
        assertTrue(plan.complete)
        assertTrue(plan.cycles.isEmpty())
        val ids = plan.ordered.map { it.id }
        assertTrue(ids.indexOf("provider.b") < ids.indexOf("framework.a"))
        assertEquals(setOf("provider.b"), plan.unresolvedPrerequisites("framework.a"))
        val b = plan.ordered.single { it.id == "provider.b" }
        assertEquals(listOf("2.0", "3.0"), b.minimumVersions)
        assertEquals(DependencyStatus.MISSING, b.status)
        assertTrue(b.required)
        val provider = plan.ordered.single { it.id == "framework.a" }
        assertEquals(DependencyStatus.OUTDATED, provider.status)
        assertEquals(listOf("123"), provider.nexusHints)
        assertFalse(plan.ordered.single { it.id == "optional.extra" }.required)
    }

    @Test fun optionalBranchesAreTraversedOnlyWhenSelected() {
        val root = manifest("Root", deps = listOf(ModDependency("Optional", isRequired = false)))
        val optional = manifest("Optional", deps = listOf(ModDependency("Optional.Child")))
        val report = report(entry(optional, enabled = false))
        val without = ModDependencyPlanner.plan(report, listOf(root))
        assertFalse(without.ordered.any { it.id == "optional.child" })
        val with = ModDependencyPlanner.plan(report, listOf(root), includeOptional = true)
        val child = with.ordered.single { it.id == "optional.child" }
        assertFalse(child.required)
        assertTrue(with.ordered.indexOf(child) < with.ordered.indexOfFirst { it.id == "optional" })
    }

    @Test fun detectsCycleAndDuplicateIdentityWithoutGuessingProvider() {
        val a = manifest("A", deps = listOf(ModDependency("B")))
        val b = manifest("B", deps = listOf(ModDependency("a")))
        val plan = ModDependencyPlanner.plan(report(entry(a), entry(b)))
        assertTrue(plan.cycles.any { it.first() == it.last() && it.toSet() == setOf("a", "b") })
        val dup = ModDependencyPlanner.plan(report(entry(b), entry(b, false, "Else/B")), listOf(a))
        assertFalse(dup.complete)
        assertEquals(DependencyStatus.AMBIGUOUS, dup.ordered.single { it.id == "b" }.status)
    }

    @Test fun incomingProviderIsNotInstalledAndContentPackRequiresProvider() {
        val pack = manifest("Pack", cpf = ContentPackFor("Provider", "2.0"))
        val provider = manifest("Provider", "2.1")
        val empty = report()
        val plan = ModDependencyPlanner.plan(empty, listOf(pack, provider))
        assertEquals(DependencyStatus.STAGED, plan.ordered.single { it.id == "provider" }.status)
        assertFalse(ModDependencyPlanner.isSatisfied(empty, "provider", listOf("2.0")))
        assertTrue(ModDependencyPlanner.isSatisfied(report(entry(provider)), "PROVIDER", listOf("2.0")))
        assertFalse(ModDependencyPlanner.isSatisfied(report(entry(provider, false)), "provider", listOf("2.0")))
        assertFalse(ModDependencyPlanner.isSatisfied(report(entry(provider), complete = false), "provider", listOf("2.0")))
        assertFalse(ModDependencyPlanner.isSatisfied(report(entry(provider), entry(provider)), "provider", listOf("2.0")))
        val stillNeeds = provider.copy(dependencies = listOf(ModDependency("New.Transitive")))
        assertFalse(ModDependencyPlanner.isSatisfied(report(entry(stillNeeds)), "provider", listOf("2.0")))
    }

    @Test fun actualManifestMustMatchSelectedIdentityAndEveryMinimum() {
        val binding = DependencyFile("provider", listOf("2.0", "3.0"), "12", "34", "Candidate")
        assertFalse(binding.matches(listOf(manifest("Wrong", "9.0"))))
        assertFalse(binding.matches(listOf(manifest("provider", "2.5"))))
        assertFalse(binding.matches(listOf(manifest("Provider", "3.0"), manifest("provider", "3.1"))))
        assertTrue(binding.matches(listOf(manifest("Provider", "3.0"), manifest("Other"))))
        assertEquals("https://www.nexusmods.com/stardewvalley/mods/12?tab=files&file_id=34&nmm=1", binding.browserUrl)
    }

    @Test fun unknownAndIncompleteEvidenceNeverEstablishReadiness() {
        val root = manifest("Root", deps = listOf(ModDependency("Provider", "2.0-beta")))
        val provider = manifest("Provider", "nightly build")
        val plan = ModDependencyPlanner.plan(report(entry(provider), complete = false), listOf(root))
        assertFalse(plan.complete)
        assertEquals(DependencyStatus.UNKNOWN_VERSION, plan.ordered.single().status)
        assertFalse(ModDependencyPlanner.isSatisfied(report(entry(provider)), "Provider", listOf("2.0-beta")))
    }
}
