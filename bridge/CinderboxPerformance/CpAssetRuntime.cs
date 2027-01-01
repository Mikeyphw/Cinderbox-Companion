using System.Globalization;
using System.Reflection;
using HarmonyLib;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using Newtonsoft.Json.Serialization;
using StardewModdingAPI;
using StardewModdingAPI.Toolkit.Serialization;

namespace CinderboxPerformance;

// Intercept only CP's non-generic leaf edit application. The asset request,
// load selection, migration, context/locale, editor creation and IsApplied
// bookkeeping remain in CP/SMAPI, including other mods' interleaved edits.
internal sealed class CpAssetRuntime
{
    private const string Owner = "Mikeyphw.CinderboxPerformance.CP05";
    private static readonly Guid SupportedMvid = new("d26326d5-5063-4482-a4b9-474ca1d7f1b1");
    private const string SupportedBuild = "2.9.1+b2d750f944dff2c0a540a02dd2af653b09e378c4";
    private static CpAssetRuntime? active;
    private readonly Harmony harmony = new(Owner);
    private readonly CpTokenCache cache;
    private readonly Type patchType, editorType;
    private readonly FieldInfo dataField, recordsField, fieldsField, moveField, textField, targetField, serializerField;
    private readonly MethodInfo target;
    private readonly MethodBase[] guarded;
    private readonly string identity;
    private readonly Type[] converters = JsonHelper.CreateDefaultSettings().Converters.Select(c => c.GetType()).ToArray();
    private long hits, misses, writes, bypasses, rejected, failures;

    private CpAssetRuntime(IModHelper helper, Assembly cp)
    {
        const string prefix = "ContentPatcher.Framework.Patches.";
        patchType = cp.GetType(prefix + "EditDataPatch", true)!;
        var editorInterface = cp.GetType(prefix + "EditData.IKeyValueEditor", true)!;
        editorType = cp.GetType(prefix + "EditData.DictionaryKeyValueEditor\u00602", true)!.MakeGenericType(typeof(string), typeof(string));
        const BindingFlags flags = BindingFlags.Instance | BindingFlags.NonPublic;
        FieldInfo Need(string name) => patchType.GetField(name, flags) ?? throw new MissingFieldException(name);
        dataField = editorType.GetField("Data", flags) ?? throw new MissingFieldException("Data");
        if (dataField.FieldType != typeof(IDictionary<string, string>)) throw new InvalidOperationException("dictionary signature");
        recordsField = Need("Records"); fieldsField = Need("Fields"); moveField = Need("MoveRecords");
        textField = Need("TextOperations"); targetField = Need("TargetField");
        serializerField = patchType.GetField("JsonSerializer", BindingFlags.Static | BindingFlags.NonPublic)!;
        if (serializerField?.FieldType != typeof(Lazy<JsonSerializer>)) throw new InvalidOperationException("serializer signature");
        target = patchType.GetMethod("ApplyEdits", flags, null, [editorInterface, typeof(char), typeof(Action<string, IMonitor>)], null)!;
        if (target == null || target.IsGenericMethod || target.IsStatic || target.ReturnType != typeof(void))
            throw new InvalidOperationException("edit signature");
        guarded = new MethodBase[] { target }
            .Concat(patchType.GetMethods(flags).Where(m => m.Name is "ApplyRecords" or "ApplyFields" or "ApplyTextOperations" or "ApplyMoveEntries" or "WarnForRecord" or "WarnForField" or "WarnForPatch"))
            .Concat(editorType.GetMethods(BindingFlags.Public | BindingFlags.Instance).Where(m => m.Name is "ParseKey" or "GetEntry" or "HasEntry" or "GetEntryType" or "RemoveEntry" or "SetEntry"))
            .Concat(new MethodBase[] { typeof(JToken).GetMethod("ToObject", [typeof(Type), typeof(JsonSerializer)])!,
                typeof(JsonSerializer).GetMethod("Deserialize", [typeof(JsonReader), typeof(Type)])! })
            .ToArray();
        if (guarded.Any(m => m == null) || guarded.Length < 15) throw new InvalidOperationException("guard signatures");
        cache = new CpTokenCache(Path.Combine(helper.DirectoryPath, "cache", "cp-asset-v1"));
        identity = string.Join("|", SupportedBuild, SupportedMvid, typeof(JsonHelper).Assembly.ManifestModule.ModuleVersionId,
            typeof(JsonSerializer).Assembly.ManifestModule.ModuleVersionId, typeof(IModHelper).Assembly.ManifestModule.ModuleVersionId,
            Environment.Version);
    }

    internal static CpAssetRuntime? Install(IModHelper helper, bool enabled, bool finalAssetOverlap, out string reason)
    {
        if (CpNativeOwnership.HasNativeFork()) { reason = "native Content Patcher owns optimization"; return null; }
        reason = "asset cache disabled";
        if (!enabled) return null;
        if (finalAssetOverlap) { reason = "asset cache reserved: PureBinarySave final-asset snapshot ownership unverified"; return null; }
        if (active != null) { reason = "asset cache already installed"; return null; }
        CpAssetRuntime? instance = null;
        try
        {
            var cp = AppDomain.CurrentDomain.GetAssemblies().SingleOrDefault(a => a.GetName().Name == "ContentPatcher");
            if (helper.ModRegistry.Get("Pathoschild.ContentPatcher")?.Manifest.Version.ToString() != "2.9.1" ||
                cp?.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion != SupportedBuild ||
                cp.ManifestModule.ModuleVersionId != SupportedMvid) { reason = "unqualified Content Patcher build"; return null; }
            instance = new CpAssetRuntime(helper, cp);
            if (instance.Conflicts()) { reason = "asset cache refused: foreign Harmony owner " + CpHookOwnership.Summary(instance.guarded, Owner); return null; }
            active = instance;
            instance.harmony.Patch(instance.target, prefix: new HarmonyMethod(typeof(CpAssetRuntime), nameof(Prefix)),
                postfix: new HarmonyMethod(typeof(CpAssetRuntime), nameof(Postfix)));
            reason = "eligible string-dictionary patch cache installed";
            return instance;
        }
        catch (Exception ex) { instance?.Stop(); reason = "asset cache refused: " + ex.GetType().Name; return null; }
    }

    private bool Conflicts() => guarded.Any(m => CpHookOwnership.HasForeign(m, Owner));
    private static object? Get(object o, string name) => o.GetType().GetProperty(name, BindingFlags.Instance | BindingFlags.Public)?.GetValue(o);
    private static bool Empty(FieldInfo field, object patch) => field.GetValue(patch) is Array { Length: 0 };
    private static bool ReadyStatic(object item) => Get(item, "IsReady") is true && Get(item, "IsMutable") is false;

    private static string? StaticKey(object? token) => token != null && ReadyStatic(token) && Get(token, "Value") is string key ? key : null;
    private static bool StaticValue(object? value, bool allowJsonNull, out string? text)
    {
        text = null;
        if (value == null) return true;
        if (!ReadyStatic(value) || Get(value, "Value") is not JValue scalar) return false;
        if (scalar.Type == JTokenType.String && scalar.Value is string str) { text = str; return true; }
        return allowJsonNull && scalar.Type == JTokenType.Null;
    }

    private bool SerializerQualified()
    {
        if (JsonConvert.DefaultSettings != null || serializerField.GetValue(null) is not Lazy<JsonSerializer> lazy) return false;
        var serializer = lazy.Value; // original CP would initialize this before the first string record conversion
        return serializer.GetType() == typeof(JsonSerializer) &&
            serializer.ContractResolver.GetType() == typeof(DefaultContractResolver) &&
            serializer.ContractResolver.ResolveContract(typeof(string)).Converter == null &&
            serializer.Converters.Select(c => c.GetType()).SequenceEqual(converters) &&
            serializer.Converters.All(c => !c.CanConvert(typeof(string)));
    }

    private static bool EligibleAssetName(string name) =>
        name.StartsWith("Data/", StringComparison.OrdinalIgnoreCase) ||
        name.StartsWith("Characters/Dialogue/", StringComparison.OrdinalIgnoreCase) ||
        name.StartsWith("Characters/Schedules/", StringComparison.OrdinalIgnoreCase) ||
        name.StartsWith("Strings/", StringComparison.OrdinalIgnoreCase);

    private CpAssetPlan? Plan(object patch, Dictionary<string, string> data, char delimiter)
    {
        if (patch.GetType() != patchType || Get(patch, "IsReady") is not true || Get(patch, "RawFromAsset") != null ||
            !Empty(targetField, patch) || !Empty(moveField, patch) || !Empty(textField, patch) ||
            Get(patch, "TargetAsset") is not IAssetName asset || !EligibleAssetName(asset.Name) ||
            Get(patch, "ContentPack") is not IContentPack pack || Get(patch, "IndexPath") is not int[] index ||
            recordsField.GetValue(patch) is not Array records || fieldsField.GetValue(patch) is not Array fields ||
            (records.Length == 0) == (fields.Length == 0) || records.Length + fields.Length > 4096) return null;
        var r = new List<CpAssetPlan.RecordEdit>(records.Length);
        var f = new List<CpAssetPlan.FieldEdit>(fields.Length);
        foreach (object record in records)
        {
            if (!ReadyStatic(record) || StaticKey(Get(record, "Key")) is not string key ||
                !StaticValue(Get(record, "Value"), false, out string? value)) return null;
            r.Add(new(key, value));
        }
        if (r.Any(edit => edit.Value != null) && !SerializerQualified()) return null;
        foreach (object field in fields)
        {
            if (!ReadyStatic(field) || StaticKey(Get(field, "EntryKey")) is not string key ||
                !int.TryParse(StaticKey(Get(field, "FieldKey")), out int i) ||
                !StaticValue(Get(field, "Value"), true, out string? value)) return null;
            f.Add(new(key, i, value ?? string.Empty));
        }
        // Tiny edits usually cost less than a disk lookup. Admit batches or
        // long string edits; no claim of speedup without device measurements.
        if (r.Count + f.Count < 4 &&
            r.Sum(edit => (long)(edit.Value?.Length ?? 0)) + f.Sum(edit => (long)edit.Value.Length +
                (data.TryGetValue(edit.Key, out string? before) ? before?.Length ?? 0 : 0)) < 4096) return null;
        // Inputs are independently length-prefixed in the plan; the identity is
        // likewise an unambiguous JSON array, including the resolved target/locale.
        string context = new JArray(identity, pack.Manifest.UniqueID, pack.Manifest.Version.ToString(), asset.Name,
            asset.LocaleCode, Get(patch, "TargetLocale"), string.Join(",", index), CultureInfo.CurrentCulture.Name,
            CultureInfo.CurrentUICulture.Name).ToString(Formatting.None);
        return CpAssetPlan.Create(context, data, r, f, delimiter);
    }

    private sealed class Frame(CpAssetRuntime runtime, CpAssetPlan plan, Dictionary<string, string> data)
    {
        internal readonly CpAssetRuntime Runtime = runtime;
        internal readonly CpAssetPlan Plan = plan;
        internal readonly Dictionary<string, string> Data = data;
        internal bool Warned;
    }

    private static bool Prefix(object __instance, object editor, char fieldDelimiter,
        ref Action<string, IMonitor>? onWarning, out Frame? __state)
    {
        __state = null;
        var runtime = active;
        if (runtime == null) return true;
        CpAssetPlan.RecordEdit[]? replay = null;
        Dictionary<string, string>? data = null;
        try
        {
            if (onWarning != null || editor.GetType() != runtime.editorType || Get(editor, "CanAddEntries") is not true || runtime.Conflicts() ||
                runtime.dataField.GetValue(editor) is not Dictionary<string, string> dict ||
                runtime.Plan(__instance, dict, fieldDelimiter) is not CpAssetPlan plan)
            { Interlocked.Increment(ref runtime.bypasses); return true; }
            data = dict;
            if (runtime.cache.TryRead(plan.Key, out JToken? cached))
                replay = plan.PrepareReplay(dict, cached!);
            if (replay == null)
            {
                Interlocked.Increment(ref runtime.misses);
                var frame = new Frame(runtime, plan, dict);
                __state = frame;
                // CP logs warnings normally; capture warning presence only. Never
                // admit a warning-producing or exceptional original application.
                onWarning = (_, _) => frame.Warned = true;
                return true;
            }
        }
        catch (Exception) { __state = null; Interlocked.Increment(ref runtime.failures); return true; }
        // All checks are complete. Do not return to the original after any writes.
        CpAssetPlan.Apply(data!, replay!);
        Interlocked.Increment(ref runtime.hits);
        return false;
    }

    private static void Postfix(Frame? __state)
    {
        if (__state == null) return;
        var runtime = __state.Runtime;
        try
        {
            if (active != runtime || __state.Warned || runtime.Conflicts() || __state.Plan.Observe(__state.Data) is not JObject postimage)
            { Interlocked.Increment(ref runtime.rejected); return; }
            if (runtime.cache.TryWrite(__state.Plan.Key, postimage)) Interlocked.Increment(ref runtime.writes);
            else Interlocked.Increment(ref runtime.rejected);
        }
        catch (Exception) { Interlocked.Increment(ref runtime.failures); }
    }

    internal bool IsActive => active == this && !Conflicts();
    internal object Report(bool inspectOwnership = true) => new { active = inspectOwnership ? IsActive : active == this, ownership = inspectOwnership ? CpHookOwnership.Describe(guarded, Owner) : null, hits, misses, writes, bypasses, rejected, failures };
    internal void Stop()
    {
        if (active == this) active = null;
        try { harmony.Unpatch(target, HarmonyPatchType.All, Owner); } catch { }
    }
}
