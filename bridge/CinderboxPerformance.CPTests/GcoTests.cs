using System.Reflection;
using CinderboxPerformance;

internal static class GcoTests
{
    private static void Check(bool ok, string reason)
    { if (!ok) throw new Exception("GCO: " + reason); }

    private abstract class Feature
    {
        public abstract string Name { get; }
        public virtual void Update(int tick) { }
    }
    private sealed class EmptyFeature : Feature { public override string Name => "empty"; }
    private sealed class ActiveFeature(List<string> calls, string id) : Feature
    {
        // Constant diagnostic name; instances still maintain their own state.
        public override string Name => "active";
        public override void Update(int tick) => calls.Add(id + ":" + tick);
    }
    private sealed class ThrowFeature : Feature
    {
        public override string Name => "throw";
        public override void Update(int tick) => throw new InvalidOperationException();
    }
    private sealed class Entry
    {
        internal readonly List<string> labels = new();
        private readonly HashSet<string> failed = new();
        private void Guard(string label, Action action)
        {
            labels.Add(label);
            if (failed.Contains(label)) return;
            try { action(); } catch { failed.Add(label); }
        }
    }
    private sealed class Leaf(float x, float y)
    {
        internal float X = x, Y = y;
    }
    private readonly record struct Pixel(byte A);

    private static void ReportContracts()
    {
        var schedule = new GcoReportSchedule();
        Check(!schedule.PeriodicDue(120, false) && !schedule.HasWorld, "no title-screen periodic export");
        schedule.WorldLoaded(120);
        Check(schedule.HasWorld && !schedule.PeriodicDue(179.9, true), "load checkpoint resets interval");
        Check(schedule.PeriodicDue(180, true) && !schedule.PeriodicDue(180, true), "periodic export bounded even on failure");
        schedule.Attempted(190);
        Check(!schedule.PeriodicDue(249, true) && schedule.PeriodicDue(250, true), "save checkpoint resets interval");
        Check(schedule.WorldEnded() && !schedule.WorldEnded() && !schedule.PeriodicDue(500, false), "one title flush then idle");
        schedule.WorldLoaded(501);
        Check(!schedule.PeriodicDue(560, true) && schedule.PeriodicDue(561, true), "next world starts new interval");

        string root = Path.Combine(Path.GetTempPath(), "gco-report-fixture-" + Guid.NewGuid().ToString("N"));
        try
        {
            var writer = new GcoReportWriter(root);
            string directory = Path.Combine(root, GcoReportWriter.Folder);
            string identity = Path.Combine(directory, GcoReportWriter.IdentityFile);
            string profile = Path.Combine(directory, GcoReportWriter.ProfileFile);
            Check(writer.TryWrite(false, new { checkpoint = "game-launched" }, out _), "identity export");
            Check(File.Exists(identity) && !File.Exists(profile), "identity cannot replace gameplay report");
            Check(writer.TryWrite(true, new { calls = 1 }, out _), "first gameplay export");
            Check(writer.TryWrite(true, new { calls = 2 }, out _), "atomic subsequent export");
            string prior = File.ReadAllText(profile);
            using (var document = System.Text.Json.JsonDocument.Parse(prior))
                Check(document.RootElement.GetProperty("calls").GetInt32() == 2, "read latest valid snapshot");
            Check(!writer.TryWrite(true, new { payload = new string('x', GcoReportWriter.MaxBytes) }, out _), "reject oversized report");
            Check(!writer.TryWrite(true, new { unsupported = typeof(GcoTests) }, out _), "serialization failure contained");
            Check(File.ReadAllText(profile) == prior, "failed reports preserve prior successful export");
            Check(writer.TryWrite(false, new { checkpoint = "new-launch" }, out _), "new identity only");
            Check(File.ReadAllText(profile) == prior, "new launch retains previous gameplay report");
            Directory.CreateDirectory(profile + ".tmp");
            Check(!writer.TryWrite(true, new { calls = 3 }, out _), "write failure contained");
            Check(File.ReadAllText(profile) == prior, "I/O failure preserves prior report");
            Directory.Delete(profile + ".tmp");
            Check(writer.TryWrite(true, new { calls = 3 }, out _), "retry after I/O failure");
            Check(Directory.GetFiles(directory).Length == 2, "bounded history; no temporary files retained");
        }
        finally { if (Directory.Exists(root)) Directory.Delete(root, true); }
    }

    internal static void Run()
    {
        ReportContracts();
        var method = typeof(Feature).GetMethod(nameof(Feature.Update))!;
        var name = typeof(Feature).GetProperty(nameof(Feature.Name))!.GetMethod!;
        var guard = typeof(Entry).GetMethod("Guard", BindingFlags.NonPublic | BindingFlags.Instance)!;
        Check(GcoIdentity.Empty(method), "base no-op recognized");
        Check(!GcoIdentity.Empty(typeof(ThrowFeature).GetMethod(nameof(Feature.Update))!), "real override retained");
        string? hash = GcoIdentity.Fingerprint("runtime-a", [method, guard]);
        Check(hash != null && GcoIdentity.Approved(hash, hash), "exact fingerprint accepted");
        Check(!GcoIdentity.Approved(hash, "") && !GcoIdentity.Approved(hash, GcoIdentity.Fingerprint("runtime-b", [method, guard])), "unknown runtime refused");
        Check(hash == GcoIdentity.Fingerprint("runtime-a", [guard, method]), "stable method ordering");

        var calls = new List<string>();
        Feature[] modules = [new EmptyFeature(), new ActiveFeature(calls, "first"), new ThrowFeature(), new ActiveFeature(calls, "last")];
        var plan = new GcoDispatchPlan<Feature, Entry, int>(modules, method, name, guard, " draw", true, true, _ => false);
        Check(plan.Skipped == 1, $"empty filtering: skipped {plan.Skipped}");
        Check(plan.CanDirect, "direct delegate admission");
        Check(plan.Matches(modules), "module snapshot matches");
        var entry = new Entry();
        plan.Run(entry, 10); plan.Run(entry, 11);
        Check(calls.SequenceEqual(new[] { "first:10", "last:10", "first:11", "last:11" }), "order and exception isolation");
        Check(entry.labels.SequenceEqual(new[] { "active draw", "throw draw", "active draw", "active draw", "throw draw", "active draw" }), "original diagnostic labels");
        var conflict = new GcoDispatchPlan<Feature, Entry, int>(modules, method, name, guard, "", true, true, m => m == method);
        Check(conflict.Skipped == 0, "patched base hook never skipped");
        var guardConflict = new GcoDispatchPlan<Feature, Entry, int>(modules, method, name, guard, "", true, true, m => m == guard);
        Check(!guardConflict.CanDirect && guardConflict.Skipped == 0, "foreign Guard retains native path");
        modules[0] = new EmptyFeature();
        Check(!plan.Matches(modules), "in-place module replacement invalidates plan");

        var random = new Random(41);
        var leaves = Enumerable.Range(0, 5000).Select(_ => new Leaf(random.Next(-2000, 8000), random.Next(-2000, 8000))).ToList();
        var index = new GcoSpatialIndex<Leaf>(l => l.X, l => l.Y);
        bool Visible(Leaf leaf, GcoBounds b) => leaf.X >= b.Left && leaf.X <= b.Right && leaf.Y >= b.Top && leaf.Y <= b.Bottom;
        for (int i = 0; i < 30; i++)
        {
            var b = new GcoBounds(i * 60 - 200, i * 50 - 120, i * 60 + 900, i * 50 + 750);
            var native = leaves.Where(l => Visible(l, b)).ToArray();
            var selected = index.Query(leaves, b);
            Check(selected.Where(l => Visible(l, b)).SequenceEqual(native), "candidate order and visible parity");
            Check(selected.Count < leaves.Count, "viewport reduces candidates");
            foreach (var leaf in selected) { leaf.X += 320; leaf.Y -= 270; }
            index.FinishUpdate();
        }
        leaves.Add(new Leaf(0, 0)); // oversized native collection must bypass
        Check(ReferenceEquals(index.Query(leaves, new(-100,-100,100,100)), leaves), "oversized spatial input uses native list");
        leaves.RemoveAt(leaves.Count - 1);
        index.Clear();
        Check(index.Query(leaves, new(0,0,500,500)).Where(l => Visible(l, new(0,0,500,500))).SequenceEqual(leaves.Where(l => Visible(l, new(0,0,500,500)))), "reset parity");

        Check(GcoRoofPixels<Pixel>.Prepare(), "pixel reader binding");
        var pixels = Enumerable.Range(0, 1024).Select(i => new Pixel((byte)(i % 256))).ToArray();
        var cache = new Dictionary<int, Pixel[]>();
        Check(GcoRoofPixels<Pixel>.Store(cache, 0, pixels), "compact store");
        Check(cache[0].Length == 0 && !ReferenceEquals(cache[0], pixels), "native cache holds token not RGBA");
        for (int i = 0; i < pixels.Length; i++)
        {
            Check((GcoRoofPixels<Pixel>.ReadAlpha(cache[0], i) > 220) == (pixels[i].A > 220), "alpha threshold parity");
            Check(GcoRoofPixels<Pixel>.ReadAlpha(pixels, i) == pixels[i].A, "native arrays remain valid");
        }
        for (int i = 1; i <= 150; i++) Check(GcoRoofPixels<Pixel>.Store(cache, i, pixels), "bounded cache store");
        Check(cache.Count <= GcoRoofPixels<Pixel>.MaxEntries && !cache.ContainsKey(0), "entry eviction");
        var mask = new GcoOpacityMask(1024 * 1024, i => (byte)(i % 256));
        Check(mask.Bytes == 128 * 1024 && mask.Alpha(220) == 0 && mask.Alpha(221) == 255, "exact bit size and boundary");
        cache.Clear();
        Check(GcoRoofPixels<Pixel>.Store(cache, 0, [new Pixel(0)]), "native clear permits fresh texture");
        Check(GcoRoofPixels<Pixel>.ReadAlpha(cache[0], 0) == 0, "no stale value after clear");

        var config = new PerformanceConfig();
        Check(!config.GCoreProfiling && !config.GCoreDispatchFilter && !config.GCoreDispatchDelegates &&
            !config.GCoreLitterCap && !config.GCoreLitterSpatial && !config.GCoreRoofCache &&
            string.IsNullOrEmpty(config.GCoreApprovedFingerprint), "all mutations default off");
        Check(GcoIdentity.Admission(hash, "", "1.13.0", true) == "experimental-source-shape" &&
            GcoIdentity.Admission(hash, "", "1.14.0", true) == "experimental-source-shape", "source-mapped versions admitted experimentally");
        Check(GcoIdentity.Admission(hash, "", "1.15.0", true) == "refused" &&
            GcoIdentity.Admission(hash, "", "1.13.0", false) == "refused" &&
            GcoIdentity.Admission(null, "", "1.13.0", true) == "refused", "unknown version, opt-out or missing fingerprint refused");
        Check(GcoIdentity.Admission(hash, new string('b', 64), "1.13.0", true) == "refused" &&
            GcoIdentity.Admission(hash, hash, "9.0.0", false) == "reviewed-fingerprint", "explicit pin never silently bypassed");
        Check(!config.ActivateGcoDefaults(null) && !config.ActivateGcoDefaults("1.15.0"), "no migration for absent/unknown G-Core");
        var active = config.Copy();
        Check(active.ActivateGcoDefaults("1.13.0") && active.GCoreActiveDefaultsApplied &&
            active.GCoreProfiling && active.GCoreDispatchFilter && active.GCoreDispatchDelegates &&
            active.GCoreLitterCap && active.GCoreLitterSpatial && active.GCoreRoofCache &&
            active.GCoreExperimentalAdmission && active.Scenario() == "custom", "all GCO active on first supported detection");
        active.GCoreRoofCache = false;
        active.GCoreExperimentalAdmission = false;
        Check(!active.ActivateGcoDefaults("1.13.0") && !active.GCoreRoofCache && !active.GCoreExperimentalAdmission, "explicit disable survives restart");
        var changed = config.Copy(); changed.GCoreRoofCache = true;
        Check(!config.SameRestartOptions(changed) && changed.Scenario() == "custom", "separate benchmark and restart");
        Console.WriteLine("GCO01–05 identity, dispatch, spatial and opacity kernel contracts passed.");
    }
}
