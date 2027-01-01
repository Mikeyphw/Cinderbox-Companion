using CinderboxPerformance;

static void Equal<T>(T actual, T expected)
{
    if (!EqualityComparer<T>.Default.Equals(actual, expected))
        throw new Exception($"Expected {expected}, got {actual}");
}
var empty = Compatibility.Inspect(new Dictionary<string, string>(), new HashSet<string>());
Equal(empty.Length, 9);
Equal(empty.Single(a => a.Id == "stardew-g-core").State, AdapterState.Missing);
Equal(empty.Single(a => a.Id == "content-patcher").State, AdapterState.Missing);
Equal(empty.Single(a => a.Id == "world").State, AdapterState.DetectedUnqualified);
var installed = new Dictionary<string, string>
{
    ["pathoschild.contentpatcher"] = "2.9.1",
    ["K4rthus.StardewGCore"] = "1.13.0",
    ["spacechase0.SpaceCore"] = "1.29.0",
    ["PeacefulEnd.AlternativeTextures"] = "9.0.0",
    ["Esca.FarmTypeManager"] = "1.0.0",
    ["PeacefulEnd.CustomCompanions"] = "1.0.0",
};
var detected = Compatibility.Inspect(installed, new HashSet<string>());
Equal(detected.Single(a => a.Id == "content-patcher").Version, "2.9.1");
Equal(detected.Single(a => a.Id == "stardew-g-core").Version, "1.13.0");
Equal(detected.Single(a => a.Id == "spacecore").State, AdapterState.DetectedUnqualified);
var overlap = Compatibility.Inspect(installed, new HashSet<string> { "ULTRASMOOTH", "purebinarysave" });
Equal(overlap.Single(a => a.Id == "content-patcher").PotentialConflicts.Length, 2);
Equal(overlap.Single(a => a.Id == "custom-companions").State, AdapterState.PotentialOverlap);
Equal(overlap.Single(a => a.Id == "custom-companions").PotentialConflicts.Length, 1);
Equal(Compatibility.Inspect(new Dictionary<string,string>(), new HashSet<string> { "ultrasmooth" }).Single(a => a.Id == "custom-companions").State, AdapterState.Missing);
Console.WriteLine("CB-PERF01 adapter compatibility contracts passed.");

