using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using System.Diagnostics;

namespace CinderboxPerformance;

// Model-preserving compilation only. Semantic branch/patch transforms are
// deliberately not admitted by serialized-model equality. CP's native parser
// remains the cold oracle. No runtime-specific values enter the cache.
internal sealed class ScoCompiledReplay(string directory)
{
    private readonly CpTokenCache disk = new(directory, 64L * 1024 * 1024, 4096);
    private readonly ScoRecent<string> observed = new(8192, 8192);
    private readonly ScoRecent<string> hot = new(256, 8L * 1024 * 1024);
    private readonly ScoRecent<CpReplayTape> templates = new(128, 8L * 1024 * 1024);
    private long templateHits, templateStores, templateRefused, templateQualificationTicks;
    private readonly ScoRecent<string> templateAttempts = new(4096, 4096);
    private readonly ScoRecent<string> refused = new(8192, 8192);
    private long hits, misses, stores, parityRefusals, failures, deferred, qualificationTicks, replayTicks, charsSaved;
    internal const int MinChars = 2048;
    internal const int FirstUseChars = 128 * 1024;
    // Cheap sampled evidence for large one-read-per-launch documents. This is
    // admission economics only; Candidate and native parity remain the oracle.
    internal static bool LargeCandidate(string source)
    {
        if (source.Length < FirstUseChars) return false;
        int whitespace = 0, samples = 0;
        int step = Math.Max(1, source.Length / 256);
        for (int i = 0; i < source.Length; i += step)
        {
            samples++;
            if (source[i] is ' ' or '\t' or '\r' or '\n') whitespace++;
        }
        return whitespace * 3 >= samples;
    }
    internal static string Key(string identity, string source) =>
        CpTokenCache.Key("sco-compiled-v3|" + identity, source);

    // Shared with CP's existing source/runtime/settings digest, no rehash of JSON.
    internal static string SharedKey(string cpKey) => CpTokenCache.Key("sco-cp-template-v3", cpKey);

    internal static string? Candidate(string source)
    {
        if (source.Length < MinChars || source.Length > ScoCompiler.MaxChars ||
            !ScoCompiler.TryDocument(source, out var doc) || doc!["Changes"] is not JArray) return null;
        // Strict JSONC lexical compaction: preserve every field, raw scalar,
        // escape, comment, trailing comma and order. No DOM round-trip.
        string? candidate = ScoCompiler.Compact(source);
        return candidate != null && candidate.Length <= source.Length * 3L / 4L ? candidate : null;
    }

    private static object? Deserialize(string json, Type type, JsonSerializerSettings settings)
    {
        using var reader = new JsonTextReader(new StringReader(json));
        return Newtonsoft.Json.JsonSerializer.CreateDefault(settings).Deserialize(reader, type);
    }

    internal bool TryReplay(string key, Type type, JsonSerializerSettings settings, out object? value)
    {
        value = null;
        if (refused.TryGet(key, out _) || disk.TryReadRejection(key, out _)) return false;
        long start = Stopwatch.GetTimestamp();
        try
        {
            if (templates.TryGet(key, out var template))
            {
                try
                {
                    using var reader = template!.OpenReader();
                    value = Newtonsoft.Json.JsonSerializer.CreateDefault(settings).Deserialize(reader, type);
                    if (value != null) { templateHits++; hits++; return true; }
                }
                catch { templateRefused++; }
                templates.Remove(key); value = null;
            }
            bool warm = hot.TryGet(key, out string? json);
            if (!warm)
            {
                if (!disk.TryRead(key, out var artifact) || artifact?["json"]?.Type != JTokenType.String)
                { misses++; return false; }
                json = (string)artifact["json"]!;
                hot.Put(key, json, json.Length * 2L);
            }
            value = Deserialize(json!, type, settings);
            if (value == null) { Reject(key); return false; }
            if (warm) TryPromoteTemplate(key, json!, type, settings, value);
            hits++;
            return true;
        }
        catch { value = null; failures++; Reject(key); return false; }
        finally { replayTicks += Stopwatch.GetTimestamp() - start; }
    }

    internal void Qualify(string key, string source, Type type, JsonSerializerSettings settings, object baseline)
    {
        if (refused.TryGet(key, out _) || disk.TryReadRejection(key, out _)) return;
        // Bounded repeated-source history and soft 200ms qualification budget.
        if (!observed.TryGet(key, out _))
        {
            observed.Put(key, key, 1);
            if (!LargeCandidate(source)) { deferred++; return; }
        }
        if (qualificationTicks + templateQualificationTicks >= Stopwatch.Frequency / 5)
        { deferred++; return; }
        long start = Stopwatch.GetTimestamp();
        try
        {
            string? compact = Candidate(source);
            if (compact == null)
            {
                // Repeated compact/minified Include files can still benefit from
                // a native-qualified immutable tape; no duplicate disk artifact.
                if (!TryPromoteTemplate(key, source, type, settings, baseline))
                    Reject(key);
                return;
            }
            object? model = Deserialize(compact, type, settings);
            if (model == null || !CpJsonAdmission.ExactModelParity(baseline, model, type, settings))
            { parityRefusals++; Reject(key, "model-parity"); return; }
            hot.Put(key, compact, compact.Length * 2L);
            charsSaved += source.Length - compact.Length;
            if (disk.TryWrite(key, new JObject { ["json"] = compact })) stores++;
            else failures++;
            TryPromoteTemplate(key, compact, type, settings, baseline);
        }
        catch { failures++; Reject(key); }
        finally { qualificationTicks += Stopwatch.GetTimestamp() - start; }
    }

    private bool TryPromoteTemplate(string key, string source, Type type, JsonSerializerSettings settings, object baseline)
    {
        if (qualificationTicks + templateQualificationTicks >= Stopwatch.Frequency / 5 || templateAttempts.TryGet(key, out _)) return false;
        templateAttempts.Put(key, key, 1);
        long start = Stopwatch.GetTimestamp();
        try
        {
            if (!ScoCompiler.TryDocument(source, out var tree) || tree!["Changes"] is not JArray) return false;
            var template = CpReplayTape.Create(tree!, 1024 * 1024);
            if (template == null) return false;
            using var reader = template.OpenReader();
            var replayed = Newtonsoft.Json.JsonSerializer.CreateDefault(settings).Deserialize(reader, type);
            if (replayed == null || !CpJsonAdmission.ExactModelParity(baseline, replayed, type, settings))
            { templateRefused++; return false; }
            templates.Put(key, template, template.EstimatedBytes); templateStores++;
            return true;
        }
        catch { templateRefused++; return false; }
        finally { templateQualificationTicks += Stopwatch.GetTimestamp() - start; }
    }

    private void Reject(string key, string? reason = null)
    {
        hot.Remove(key);
        templates.Remove(key);
        refused.Put(key, key, 1);
        if (reason != null) disk.RememberRejection(key, reason);
    }
    internal object Report() => new { hits, misses, stores, templateHits, templateStores, templateRefused, templateQualificationMs = templateQualificationTicks * 1000d / Stopwatch.Frequency, templates = templates.Report(), parityRefusals, deferred, failures, charsSaved,
        qualificationMs = qualificationTicks * 1000d / Stopwatch.Frequency,
        replayMs = replayTicks * 1000d / Stopwatch.Frequency, hot = hot.Report(), disk = disk.Report() };
}
