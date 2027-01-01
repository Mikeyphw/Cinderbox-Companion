using System.Reflection;
using System.Runtime.CompilerServices;
using HarmonyLib;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace CinderboxPerformance;

// CPU pixels only: no GPU texture ownership, shared mutable arrays or cross-
// generation reuse. The original loader remains authoritative on every miss.
internal sealed class ScoRawImageRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.SCO04HF06";
    private static ScoRawImageRuntime? active;
    private readonly Harmony harmony = new(Owner);
    private readonly IModHelper helper;
    private readonly MethodInfo method;
    private readonly ScoRecent<Entry> cache = new(128, 24L * 1024 * 1024, 1024);
    private readonly ConditionalWeakTable<object, Identity> identities = new();
    private readonly object gate = new();
    private sealed record Identity(long Id);
    private sealed record Entry(int Width, int Height, Array Pixels);
    private sealed record State(string Key, long Generation);
    private long generation, nextId, hits, stores, refused;
    private ScoRawImageRuntime(IModHelper helper, MethodInfo method) { this.helper = helper; this.method = method; }

    internal static ScoRawImageRuntime? Install(IModHelper helper, bool enabled)
    {
        if (CpNativeOwnership.HasNativeFork()) { return null; }
        if (!enabled || active != null) return null;
        ScoRawImageRuntime? r = null;
        try
        {
            var cp = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "ContentPatcher");
            if (cp?.ManifestModule.ModuleVersionId != new Guid("d26326d5-5063-4482-a4b9-474ca1d7f1b1")) return null;
            var type = cp.GetType("ContentPatcher.Framework.Patches.EditImagePatch", true)!;
            var target = type.GetMethods(BindingFlags.Instance | BindingFlags.NonPublic | BindingFlags.Public).Single(m => m.Name == "LoadSourceImage");
            var p = target.GetParameters();
            if (target.ReturnType != typeof(void) || p.Length != 5 || p[0].ParameterType != typeof(string) ||
                p[1].ParameterType != typeof(int).MakeByRefType() || p[2].ParameterType != typeof(int).MakeByRefType() ||
                p[3].ParameterType.GetElementType()?.IsArray != true ||
                p[3].ParameterType.GetElementType()?.GetElementType()?.FullName is not ("Microsoft.Xna.Framework.Color" or "System.UInt32") ||
                p[4].ParameterType.GetElementType()?.FullName != "Microsoft.Xna.Framework.Graphics.Texture2D" ||
                CpHookOwnership.HasForeign(target, Owner)) return null;
            r = new(helper, target); active = r;
            r.harmony.Patch(target, prefix: new HarmonyMethod(typeof(ScoRawImageRuntime), nameof(Prefix)),
                postfix: new HarmonyMethod(typeof(ScoRawImageRuntime), nameof(Postfix)));
            helper.Events.Content.AssetsInvalidated += r.Invalidated;
            helper.Events.GameLoop.DayStarted += r.Day;
            helper.Events.GameLoop.ReturnedToTitle += r.Title;
            return r;
        }
        catch { r?.Stop(); return null; }
    }

    private static bool Prefix(object __instance, object[] __args, out State? __state)
    {
        __state = null;
        if (active is not { } r || __args[0] is not string path || path.Length > 4096) return true;
        try
        {
            if (CpHookOwnership.HasForeign(r.method, Owner)) return true;
            string key = r.identities.GetValue(__instance, _ => new(Interlocked.Increment(ref r.nextId))).Id + "|" + path;
            lock (r.gate)
            {
                if (r.cache.TryGet(key, out var item))
                {
                    Array copy = (Array)item!.Pixels.Clone();
                    __args[1] = item.Width; __args[2] = item.Height; __args[3] = copy; __args[4] = null!;
                    r.hits++; return false;
                }
                __state = new(key, r.generation);
            }
        }
        catch { Interlocked.Increment(ref r.refused); }
        return true;
    }

    private static void Postfix(object[] __args, State? __state)
    {
        if (active is not { } r || __state == null || __args[1] is not int width || __args[2] is not int height ||
            __args[3] is not Array raw || __args[4] != null || width <= 0 || height <= 0 ||
            (long)width * height != raw.LongLength || raw.LongLength > 2L * 1024 * 1024) return;
        try
        {
            lock (r.gate)
            {
                if (__state.Generation != r.generation) return;
                r.cache.Put(__state.Key, new(width, height, (Array)raw.Clone()), 128L + 2L * __state.Key.Length + raw.LongLength * 4);
                r.stores++;
            }
        }
        catch { Interlocked.Increment(ref r.refused); }
    }
    private void Reset() { lock (gate) { generation++; cache.Clear(); } }
    private void Invalidated(object? s, AssetsInvalidatedEventArgs e) => Reset();
    private void Day(object? s, DayStartedEventArgs e) => Reset();
    private void Title(object? s, ReturnedToTitleEventArgs e) => Reset();
    internal static bool Owns(MethodBase target) => active is { } r && r.method == target && !CpHookOwnership.HasForeign(target, Owner);
    internal object Report() { lock (gate) return new { generation, hits, stores, refused, cache = cache.Report() }; }
    internal void Stop()
    {
        if (active == this) active = null;
        helper.Events.Content.AssetsInvalidated -= Invalidated;
        helper.Events.GameLoop.DayStarted -= Day;
        helper.Events.GameLoop.ReturnedToTitle -= Title;
        try { harmony.Unpatch(method, HarmonyPatchType.All, Owner); } catch { }
        Reset();
    }
}
