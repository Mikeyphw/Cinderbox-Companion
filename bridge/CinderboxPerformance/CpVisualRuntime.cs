using System.Diagnostics;
using System.Reflection;
using System.Runtime.InteropServices;
using HarmonyLib;
using StardewModdingAPI;

namespace CinderboxPerformance;

internal sealed class CpVisualRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.CP06";
    private const string Build = "2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4";
    private static readonly Guid CpMvid = new("d26326d5-5063-4482-a4b9-474ca1d7f1b1");
    private static CpVisualRuntime? active;
    [ThreadStatic] private static CpVisualRuntime? mapScope;
    private readonly Harmony harmony = new(Owner);
    private readonly List<MethodBase> installed = [];
    private readonly CpTilesheetCache sheets = new();
    private MethodBase[] textureGuards = [], mapGuards = [];
    private Func<Array, int, int, bool>? scan;
    private FieldInfo[] rectFields = [];
    private object? overlay, replace;
    private Type? imageEdit, mapEdit;
    private bool texture, map;
    private string textureReason = "disabled", mapReason = "disabled";
    private long opaquePatches, opaquePixels, textureFallbacks, mapHits, mapMisses, validWarps, warpFallbacks, failures;
    private const BindingFlags Private = BindingFlags.Instance | BindingFlags.NonPublic;
    private const BindingFlags Public = BindingFlags.Instance | BindingFlags.Public;

    internal static CpVisualRuntime? Install(IModHelper helper, bool textures, bool maps, out string reason)
    {
        if (CpNativeOwnership.HasNativeFork()) { reason = "native Content Patcher owns optimization"; return null; }
        reason = "visual optimizations disabled";
        if (!textures && !maps) return null;
        if (active != null) { reason = "visual optimizations already installed"; return null; }
        CpVisualRuntime? r = null;
        try
        {
            var cp = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "ContentPatcher");
            if (helper.ModRegistry.Get("Pathoschild.ContentPatcher")?.Manifest.Version.ToString() != "2.9.1" ||
                cp?.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion != Build ||
                cp.ManifestModule.ModuleVersionId != CpMvid)
            { reason = "unqualified Content Patcher build"; return null; }
            var smapi = typeof(IModHelper).Assembly;
            string? pinned = typeof(CpVisualRuntime).Assembly.GetCustomAttributes<AssemblyMetadataAttribute>()
                .SingleOrDefault(a => a.Key == "CinderboxSmapiMvid")?.Value;
            if (!Guid.TryParse(pinned, out Guid expected) || smapi.ManifestModule.ModuleVersionId != expected)
            { reason = "unqualified Android SMAPI build"; return null; }

            r = new CpVisualRuntime();
            active = r;
            if (textures) r.InstallTexture(cp, smapi);
            if (maps) r.InstallMap(cp, smapi);
            reason = $"texture: {r.textureReason}; map: {r.mapReason}";
            return r;
        }
        catch (Exception ex) { r?.Stop(); reason = "visual optimizations refused: " + ex.GetType().Name; return null; }
    }

    private static bool Conflicts(IEnumerable<MethodBase> methods) =>
        methods.Any(m => CpHookOwnership.HasForeign(m, Owner));
    private static MethodInfo Need(Type type, string name, BindingFlags flags, Type[] args, Type result)
    {
        var m = type.GetMethod(name, flags, null, args, null);
        if (m == null || m.IsStatic || m.IsGenericMethod || m.ReturnType != result) throw new MissingMethodException(type.FullName, name);
        return m;
    }
    private void Patch(MethodBase method, string prefix, string? postfix = null, string? finalizer = null)
    {
        installed.Add(method);
        HarmonyMethod Hook(string name) => new(typeof(CpVisualRuntime), name);
        harmony.Patch(method, prefix: Hook(prefix), postfix: postfix == null ? null : Hook(postfix),
            finalizer: finalizer == null ? null : Hook(finalizer));
    }
    private void Rollback(int start)
    {
        for (int i = installed.Count - 1; i >= start; i--)
        {
            try { harmony.Unpatch(installed[i], HarmonyPatchType.All, Owner); } catch { }
            installed.RemoveAt(i);
        }
    }
    private void InstallTexture(Assembly cp, Assembly smapi)
    {
        int start = installed.Count;
        try
        {
            imageEdit = cp.GetType("ContentPatcher.Framework.Patches.EditImagePatch", true)!;
            var image = smapi.GetType("StardewModdingAPI.Framework.Content.AssetDataForImage", true)!;
            var method = image.GetMethods(Private).Single(m => m.Name == "PatchImageImpl");
            var p = method.GetParameters().Select(x => x.ParameterType).ToArray();
            if (method.IsGenericMethod || method.IsStatic || method.ReturnType != typeof(void) || p.Length != 7 ||
                p[0].GetElementType()?.FullName != "Microsoft.Xna.Framework.Color" || !p[0].IsSZArray ||
                p[1] != typeof(int) || p[2] != typeof(int) || p[3].FullName != "Microsoft.Xna.Framework.Rectangle" ||
                p[3] != p[4] || p[5].FullName != "StardewModdingAPI.PatchMode" || !p[5].IsEnum || p[6] != typeof(int))
                throw new InvalidOperationException("image signature");
            rectFields = new[] { "X", "Y", "Width", "Height" }.Select(n => p[3].GetField(n, Public)!).ToArray();
            if (rectFields.Any(f => f?.FieldType != typeof(int))) throw new InvalidOperationException("rectangle layout");
            Type color = p[0].GetElementType()!;
            if (!BitConverter.IsLittleEndian || Marshal.SizeOf(color) != 4 || !color.IsValueType) throw new InvalidOperationException("color layout");
            scan = (Func<Array, int, int, bool>)typeof(CpVisualOps).GetMethod(nameof(CpVisualOps.ScanColors), BindingFlags.Static | BindingFlags.NonPublic)!
                .MakeGenericMethod(color).CreateDelegate(typeof(Func<Array, int, int, bool>));
            var sample = Array.CreateInstance(color, 2);
            sample.SetValue(Activator.CreateInstance(color, [1, 2, 3, 255]), 0);
            sample.SetValue(Activator.CreateInstance(color, [255, 255, 255, 254]), 1);
            if (!scan(sample, 0, 1) || scan(sample, 1, 1)) throw new InvalidOperationException("color alpha layout");
            overlay = Enum.Parse(p[5], "Overlay"); replace = Enum.Parse(p[5], "Replace");
            textureGuards = new MethodBase[] { method }.Concat(image.GetMethods(Public).Where(m => m.Name == "PatchImage"))
                .Concat(imageEdit.GetMethods(Public).Where(m => m.Name == "Edit")).ToArray();
            if (Conflicts(textureGuards)) throw new InvalidOperationException("foreign Harmony owner");
            Patch(method, nameof(TexturePrefix));
            texture = true; textureReason = "opaque overlays enabled";
        }
        catch (Exception ex) { texture = false; Rollback(start); textureReason = "refused: " + ex.GetType().Name + " " + CpHookOwnership.Summary(textureGuards, Owner); }
    }
    private void InstallMap(Assembly cp, Assembly smapi)
    {
        int start = installed.Count;
        try
        {
            mapEdit = cp.GetType("ContentPatcher.Framework.Patches.EditMapPatch", true)!;
            var asset = smapi.GetType("StardewModdingAPI.Framework.Content.AssetDataForMap", true)!;
            var mapMethod = asset.GetMethods(Public).Single(m => m.Name == "PatchMap");
            var p = mapMethod.GetParameters().Select(x => x.ParameterType).ToArray();
            if (mapMethod.IsStatic || mapMethod.IsGenericMethod || mapMethod.ReturnType != typeof(void) || p.Length != 4 ||
                p[0].FullName != "xTile.Map" || Nullable.GetUnderlyingType(p[1])?.FullName != "Microsoft.Xna.Framework.Rectangle" ||
                p[1] != p[2] || p[3].FullName != "StardewModdingAPI.PatchMapMode")
                throw new InvalidOperationException("map signature");
            var normal = Need(asset, "NormalizeTilesheetPathForComparison", Private, [typeof(string)], typeof(string));
            var warp = Need(mapEdit, "ValidateWarp", Private, [typeof(string), typeof(string).MakeByRefType()], typeof(bool));
            var cpApply = mapEdit.GetMethods(Private).Single(m => m.Name == "TryApplyMapPatch");
            mapGuards = [mapMethod, normal, warp, cpApply];
            if (Conflicts(mapGuards)) throw new InvalidOperationException("foreign Harmony owner");
            Patch(mapMethod, nameof(MapPrefix), finalizer: nameof(MapFinalizer));
            Patch(normal, nameof(NormalPrefix), nameof(NormalPostfix));
            Patch(warp, nameof(WarpPrefix));
            map = true; mapReason = "tilesheet normalization and warp validation enabled";
        }
        catch (Exception ex) { map = false; Rollback(start); mapReason = "refused: " + ex.GetType().Name + " " + CpHookOwnership.Summary(mapGuards, Owner); }
    }
    private static bool CalledBy(Type? type, string name)
    {
        if (type == null) return false;
        foreach (var frame in new StackTrace(false).GetFrames())
        {
            var m = frame.GetMethod();
            if (m?.DeclaringType == type && m.Name == name) return true;
        }
        return false;
    }

    private static void TexturePrefix(object[] __args)
    {
        var r = active;
        if (r?.texture != true) return;
        try
        {
            if (!Equals(__args[5], r.overlay) || __args[0] is not Array source) return;
            var a = __args[3]; var f = r.rectFields;
            if (!CpVisualOps.TryRegion(source.Length, (int)__args[1], (int)__args[2],
                (int)f[0].GetValue(a)!, (int)f[1].GetValue(a)!, (int)f[2].GetValue(a)!, (int)f[3].GetValue(a)!,
                (int)__args[6], out int offset, out int count) ||
                !CalledBy(r.imageEdit, "Edit") || Conflicts(r.textureGuards)) return;
            if (!r.scan!(source, offset, count)) { Interlocked.Increment(ref r.textureFallbacks); return; }
            // Do not skip SMAPI: its original bounds validation and SetData still execute.
            __args[5] = r.replace!;
            Interlocked.Increment(ref r.opaquePatches);
            Interlocked.Add(ref r.opaquePixels, count);
        }
        catch (Exception) { Interlocked.Increment(ref r.failures); }
    }

    private static void MapPrefix(out CpVisualRuntime? __state)
    {
        __state = mapScope;
        mapScope = null;
        var r = active;
        try
        {
            if (r?.map == true && !Conflicts(r.mapGuards) && CalledBy(r.mapEdit, "TryApplyMapPatch")) mapScope = r;
        }
        catch (Exception) { if (r != null) Interlocked.Increment(ref r.failures); }
    }
    private static Exception? MapFinalizer(Exception? __exception, CpVisualRuntime? __state)
    { mapScope = __state; return __exception; }
    private static bool NormalPrefix(string? __0, ref string __result, out bool __state)
    {
        __state = false;
        var r = mapScope;
        if (r == null || r != active || !r.map || __0 == null || __0.Length > CpTilesheetCache.MaxChars) return true;
        try
        {
            if (r.sheets.TryGet(__0, out var value))
            { __result = value; Interlocked.Increment(ref r.mapHits); return false; }
            __state = true; Interlocked.Increment(ref r.mapMisses);
        }
        catch (Exception) { Interlocked.Increment(ref r.failures); }
        return true;
    }
    private static void NormalPostfix(string? __0, string __result, bool __state)
    {
        var r = mapScope;
        if (__state && r != null && r == active && __0 != null)
            try { r.sheets.Add(__0, __result); } catch (Exception) { Interlocked.Increment(ref r.failures); }
    }
    private static bool WarpPrefix(string? __0, ref string? __1, ref bool __result)
    {
        var r = active;
        if (r?.map != true) return true;
        try
        {
            if (!Conflicts(r.mapGuards) && CpVisualOps.ValidWarp(__0))
            { __1 = null; __result = true; Interlocked.Increment(ref r.validWarps); return false; }
            Interlocked.Increment(ref r.warpFallbacks);
        }
        catch (Exception) { Interlocked.Increment(ref r.failures); }
        return true;
    }

    internal bool TextureActive => texture && !Conflicts(textureGuards);
    internal bool MapActive => map && !Conflicts(mapGuards);
    internal bool IsActive => TextureActive || MapActive;
    internal void Stop()
    {
        texture = map = false;
        if (active == this) active = null;
        Rollback(0); sheets.Clear();
    }
    internal object Report(bool inspectOwnership = true) => new { texture = inspectOwnership ? TextureActive : texture, map = inspectOwnership ? MapActive : map, textureReason, mapReason,
        textureOwnership = inspectOwnership ? CpHookOwnership.Describe(textureGuards, Owner) : null, mapOwnership = inspectOwnership ? CpHookOwnership.Describe(mapGuards, Owner) : null, opaquePatches, opaquePixels,
        textureFallbacks, mapHits, mapMisses, tilesheetEntries = sheets.Count, validWarps, warpFallbacks, failures };
}
