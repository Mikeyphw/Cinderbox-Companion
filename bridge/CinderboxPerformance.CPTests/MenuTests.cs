using CinderboxPerformance;
using StardewModdingAPI;

// Standalone fixture only. The real adapter compiles against SMAPI's actual IManifest.
namespace StardewModdingAPI
{
    public interface IManifest { }
}
internal static class MenuTests
{
    private sealed class Manifest : IManifest { }
    private sealed class FakeApi : IGenericModConfigMenuApi
    {
        internal Action? Reset, Save;
        internal bool TitleOnly;
        internal readonly Dictionary<string, (Func<bool> Get, Action<bool> Set)> Bools = new();
        internal (Func<string> Get, Action<string> Set, string[] Values, string Id) Mode;
        internal readonly Dictionary<string, (Func<string> Get, Action<string> Set)> Text = new();
        internal readonly List<Func<string>> Paragraphs = [];
        internal readonly List<string> Sections = [];
        public void Register(IManifest mod, Action reset, Action save, bool titleScreenOnly = false)
        { Reset = reset; Save = save; TitleOnly = titleScreenOnly; }
        public void Unregister(IManifest mod) { }
        public void AddSectionTitle(IManifest mod, Func<string> text, Func<string>? tooltip = null) => Sections.Add(text());
        public void AddParagraph(IManifest mod, Func<string> text) => Paragraphs.Add(text);
        public void AddBoolOption(IManifest mod, Func<bool> getValue, Action<bool> setValue, Func<string> name,
            Func<string>? tooltip = null, string? fieldId = null) => Bools.Add(fieldId!, (getValue, setValue));
        public void AddTextOption(IManifest mod, Func<string> getValue, Action<string> setValue, Func<string> name,
            Func<string>? tooltip = null, string[]? allowedValues = null, Func<string, string>? formatAllowedValue = null,
            string? fieldId = null) {
            Text.Add(fieldId!, (getValue, setValue));
            if (fieldId == nameof(PerformanceConfig.ContentPatcherMode)) Mode = (getValue, setValue, allowedValues!, fieldId!);
        }
    }
    private static void Check(bool ok, string why) { if (!ok) throw new Exception(why); }
    internal static void Run()
    {
        PerformanceConfig current = new();
        int writes = 0;
        bool fail = false;
        var api = new FakeApi();
        PerformanceMenu.Register(api, new Manifest(), () => current, next =>
        {
            if (fail) throw new IOException("fixture write failure");
            writes++;
            current = next;
        }, () => "live status");
        Check(!api.TitleOnly && api.Reset != null && api.Save != null, "in-game config registered");
        Check(api.Bools.Count == 22 && api.Text.Count == 3 && api.Mode.Id == nameof(PerformanceConfig.ContentPatcherMode), "all toggles and three text settings");
        Check(api.Mode.Values.SequenceEqual(new[] { "Off", "Profile", "Replay" }) && api.Mode.Get() == "Profile", "restricted dropdown");
        Check(api.Bools[nameof(PerformanceConfig.ContentPatcherHotCache)].Get(), "existing default hot tier");
        string[] gco = [nameof(PerformanceConfig.GCoreProfiling), nameof(PerformanceConfig.GCoreDispatchFilter),
            nameof(PerformanceConfig.GCoreDispatchDelegates), nameof(PerformanceConfig.GCoreLitterCap),
            nameof(PerformanceConfig.GCoreLitterSpatial), nameof(PerformanceConfig.GCoreRoofCache)];
        Check(gco.All(id => api.Bools.ContainsKey(id) && !api.Bools[id].Get()), "G-Core switches default off");
        Check(api.Bools[nameof(PerformanceConfig.GCoreExperimentalAdmission)].Get(), "experimental admission exposed");
        var initial = current.Copy();
        api.Bools[nameof(PerformanceConfig.SaveOptimizerInterop)].Set(false);
        Check(current.SaveOptimizerInterop, "interop option remains staged");
        Check(api.Bools[nameof(PerformanceConfig.SerializerWarmupEnabled)].Get(), "serializer switch default on");
        var warmupOff = initial.Copy(); warmupOff.SerializerWarmupEnabled = false;
        Check(warmupOff.SaveOptimizerInterop && !warmupOff.SameRestartOptions(initial), "independent warmup switch requires restart");
        api.Reset!();
        api.Mode.Set("Replay");
        foreach (var option in api.Bools.Values) option.Set(true);
        Check(writes == 0 && current.ContentPatcherMode == "Profile" && current.SameRestartOptions(initial), "no live mutation before save");
        api.Save!();
        Check(writes == 1 && current.ContentPatcherMode == "Replay" &&
            current.ContentPatcherExpressions && current.ContentPatcherPatchEvaluation &&
            current.ContentPatcherAssetCache && current.ContentPatcherTexturePatches && current.ContentPatcherMapPatches && current.ContentPatcherIncludeOptimization && current.ContentPatcherIncludeStructure && current.ContentPatcherAdaptiveReplay && current.DetailedProfilingEnabled &&
            current.GCoreProfiling && current.GCoreDispatchFilter && current.GCoreDispatchDelegates && current.GCoreLitterCap && current.GCoreLitterSpatial && current.GCoreRoofCache,
            "save maps every option to real config");
        Check(!initial.SameRestartOptions(current), "restart detection");
        Check(api.Paragraphs.Any(p => p() == "live status"), "session status wired");
        api.Reset!();
        Check(current.ContentPatcherMode == "Replay" && api.Mode.Get() == "Profile", "reset stages defaults");
        api.Save!();
        Check(writes == 2 && current.SameRestartOptions(initial) && current.ContentPatcherHotCache &&
            current.ContentPatcherMode == "Profile" && gco.All(id => !api.Bools[id].Get()), "reset restores defaults");
        api.Mode.Set("Off");
        fail = true;
        try { api.Save!(); throw new Exception("expected write failure"); } catch (IOException) { }
        Check(current.ContentPatcherMode == "Profile" && api.Mode.Get() == "Profile", "failed save discards staged values");
        current.ContentPatcherMode = "replay";
        Check(api.Mode.Get() == "Replay", "menu re-reads current config after console change");
        current.ContentPatcherMode = "typo";
        Check(api.Mode.Get() == "Profile", "invalid existing configuration normalized in menu");
        Console.WriteLine("GMCM configuration callback contracts passed.");
    }
}
