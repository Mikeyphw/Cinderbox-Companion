import pathlib
import unittest

MOD = pathlib.Path(__file__).resolve().parents[2] / "bridge/CinderboxPerformance"


class Alpha11Contracts(unittest.TestCase):
    def test_recursive_native_construction(self):
        source = (MOD / "ScoPartRuntime.cs").read_text()
        self.assertIn('GetNestedType("TokenStringPart"', source)
        self.assertIn("Expression.New(r.target", source)
        self.assertIn("Expression.New(partCtor", source)
        self.assertIn("CpIncludeRuntime.PartConstructionScope", source)
        self.assertIn("snapshot.AnyForeign(guards, Owner)", source)
        self.assertNotIn("MemberwiseClone", source)
        self.assertIn("partRuntime?.Qualify(snapshot)", (MOD / "CpIncludeRuntime.cs").read_text())

    def test_scoped_positive_resolution(self):
        source = (MOD / "ScoResolutionRuntime.cs").read_text()
        for expected in ('generic.GetMethod("Save"', 'generic.GetMethod("Remove"',
                         'mod.GetMethod("AddAliasTokenName"', "MutationFinalizer",
                         "Expression.Coalesce(Call(p)", "!__1 && found != null",
                         "scope = __state", "mutationDepth != 0"):
            self.assertIn(expected, source)
        self.assertNotIn(".GetValues(", source)
        memo = (MOD / "ScoResolutionMemo.cs").read_text()
        self.assertIn("contexts.Clear()", memo)
        self.assertIn("ReferenceEqualityComparer.Instance", memo)

    def test_xml_reader_native_handoff(self):
        source = (MOD / "SvoXmlReaderRuntime.cs").read_text()
        self.assertIn('GetMethod("CreateFastXmlReaderSettings"', source)
        self.assertIn('GetField("_commonXmlNames"', source)
        self.assertIn("typeof(NameTable).GetConstructor", source)
        self.assertIn("matches.Length != 1", source)
        self.assertIn("r.pool.Take(r.Epoch)", source)
        self.assertNotIn("Deserialize(", source)
        self.assertNotIn("IsMobileOrEmulated", source)
        pool = (MOD / "SvoXmlNamePool.cs").read_text()
        self.assertIn("ready = null; offset = 0", pool)
        self.assertIn("generation < epoch", pool)
        self.assertIn("return new NameTable()", pool)

    def test_spacecore_registration_native_ownership(self):
        source = (MOD / "SvoSerializerRegistration.cs").read_text()
        self.assertIn("52bb332d-872c-4bb3-99c5-cdc6289f7d8c", source)
        self.assertIn('GetMethod("RegisterSerializerType"', source)
        self.assertIn('GetMethod("InitializeSerializer"', source)
        self.assertIn("postfix:", source)
        self.assertIn("ConditionalWeakTable<XmlSerializer", source)
        self.assertNotIn("new XmlSerializer(", source)
        warmup = (MOD / "SvoSerializerWarmup.cs").read_text()
        self.assertIn("registration?.Generation", warmup)
        self.assertIn("pending.AddFirst", warmup)
        self.assertIn("while (pending.Count > Limit)", warmup)
