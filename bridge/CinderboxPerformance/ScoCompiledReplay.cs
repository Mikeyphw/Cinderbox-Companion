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
    private readonly ScoRecent<string> refused = new(8192, 8192);
    private long hits, misses, stores, parityRefusals, failures, deferred, qualificationTicks, replayTicks, charsSaved;
    internal const int MinChars = 16384;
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
        CpTokenCache.Key("sco-compiled-v2|" + identity, source);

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
            if (!hot.TryGet(key, out string? json))
            {
                if (!disk.TryRead(key, out var artifact) || artifact?["json"]?.Type != JTokenType.String)
                { misses++; return false; }
                json = (string)artifact["json"]!;
                hot.Put(key, json, json.Length * 2L);
            }
            value = Deserialize(json!, type, settings);
            if (value == null) { Reject(key); return false; }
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
        if (qualificationTicks >= Stopwatch.Frequency / 5)
        { deferred++; return; }
        long start = Stopwatch.GetTimestamp();
        try
        {
            string? compact = Candidate(source);
            if (compact == null) { Reject(key, "token-parse"); return; }
            object? model = Deserialize(compact, type, settings);
            if (model == null || !CpJsonAdmission.ExactModelParity(baseline, model, type, settings))
            { parityRefusals++; Reject(key, "model-parity"); return; }
            if (disk.TryWrite(key, new JObject { ["json"] = compact }))
            { stores++; charsSaved += source.Length - compact.Length; hot.Put(key, compact, compact.Length * 2L); }
            else failures++;
        }
        catch { failures++; Reject(key); }
        finally { qualificationTicks += Stopwatch.GetTimestamp() - start; }
    }

    private void Reject(string key, string? reason = null)
    {
        hot.Remove(key);
        refused.Put(key, key, 1);
        if (reason != null) disk.RememberRejection(key, reason);
    }
    internal object Report() => new { hits, misses, stores, parityRefusals, deferred, failures, charsSaved,
        qualificationMs = qualificationTicks * 1000d / Stopwatch.Frequency,
        replayMs = replayTicks * 1000d / Stopwatch.Frequency, hot = hot.Report(), disk = disk.Report() };
}
