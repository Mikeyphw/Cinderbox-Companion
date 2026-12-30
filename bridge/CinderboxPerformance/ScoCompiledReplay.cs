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
    private readonly ScoAdmissionBudget budget = new();
    private readonly ScoRecent<string> observed = new(8192, 8192);
    private readonly ScoRecent<string> hot = new(256, 8L * 1024 * 1024);
    private readonly ScoRecent<CpReplayTape> templates = new(128, 8L * 1024 * 1024);
    private long templateHits, templateStores, templateDiskHits, templateDiskStores, economicRefusals, templateRefused, templateQualificationTicks;
    private readonly ScoRecent<string> uneconomic = new(4096, 4096);
    private readonly ScoRecent<string> templateAttempts = new(4096, 4096);
    private readonly ScoRecent<string> refused = new(8192, 8192);
    private readonly ScoRecent<string> absent = new(4096, 4096);
    private long absentHits;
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
        CpTokenCache.Key("sco-compiled-v4|" + identity, source);

    // Shared with CP's existing source/runtime/settings digest, no rehash of JSON.
    internal static string SharedKey(string cpKey) => CpTokenCache.Key("sco-cp-template-v4", cpKey);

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
        if (refused.TryGet(key, out _) || uneconomic.TryGet(key, out _) || disk.TryReadRejection(key, out _)) return false;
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
                if (absent.TryGet(key, out _)) { absentHits++; misses++; return false; }
                if (!disk.TryRead(key, out var artifact)) { absent.Put(key, key, 1); misses++; return false; }
                if (artifact?["template"] is JObject tree)
                {
                    try
                    {
                        var stored = CpReplayTape.Create(tree, 1024 * 1024);
                        if (stored != null)
                        {
                            using var storedReader = stored.OpenReader();
                            value = Newtonsoft.Json.JsonSerializer.CreateDefault(settings).Deserialize(storedReader, type);
                            if (value != null)
                            {
                                templates.Put(key, stored, stored.EstimatedBytes);
                                templateDiskHits++; templateHits++; hits++; return true;
                            }
                        }
                    }
                    catch { templateRefused++; }
                    value = null;
                }
                if (artifact?["json"]?.Type != JTokenType.String) { misses++; return false; }
                json = (string)artifact["json"]!;
                hot.Put(key, json, json.Length * 2L);
            }
            value = Deserialize(json!, type, settings);
            if (value == null) { Reject(key); return false; }
            if (warm && TryPromoteTemplate(key, json!, type, settings, value, 0, out var promoted))
                PublishTemplate(key, promoted!, json);
            hits++;
            return true;
        }
        catch { value = null; failures++; Reject(key); return false; }
        finally { replayTicks += Stopwatch.GetTimestamp() - start; }
    }

    internal void Qualify(string key, string source, Type type, JsonSerializerSettings settings, object baseline, long referenceTicks = 0)
    {
        if (refused.TryGet(key, out _) || uneconomic.TryGet(key, out _) || disk.TryReadRejection(key, out _)) return;
        // Repeated-source history and rechargeable bounded qualification budget.
        if (!observed.TryGet(key, out _))
        {
            observed.Put(key, key, 1);
            if (!LargeCandidate(source)) { deferred++; return; }
        }
        if (!budget.CanSpend())
        { deferred++; return; }
        long start = Stopwatch.GetTimestamp(), templateBefore = templateQualificationTicks;
        try
        {
            string? compact = Candidate(source);
            if (compact == null)
            {
                // Repeated minified Includes can use a persistent qualified
                // parsed template when CP has no matching qualified disk tree.
                if (TryPromoteTemplate(key, source, type, settings, baseline, referenceTicks, out var parsed))
                {
                    if (parsed != null) PublishTemplate(key, parsed);
                }
                // Budget/size/cost refusals are not persistent semantic negatives.
                else if (templateAttempts.TryGet(key, out _) && !uneconomic.TryGet(key, out _)) Reject(key);
                return;
            }
            long candidateStart = Stopwatch.GetTimestamp();
            object? model = Deserialize(compact, type, settings);
            long candidateTicks = Stopwatch.GetTimestamp() - candidateStart;
            if (model == null || !CpJsonAdmission.ExactModelParity(baseline, model, type, settings))
            { parityRefusals++; Reject(key, "model-parity"); return; }
            if (!Worthwhile(candidateTicks, referenceTicks))
            {
                // Try the actual parsed representation before marking the compact
                // route uneconomic relative to the measured CP disk+model cost.
                if (TryPromoteTemplate(key, compact, type, settings, baseline, referenceTicks, out var economicTree))
                    PublishTemplate(key, economicTree!);
                else { economicRefusals++; uneconomic.Put(key, key, 1); }
                return;
            }
            hot.Put(key, compact, compact.Length * 2L);
            charsSaved += source.Length - compact.Length;
            if (TryPromoteTemplate(key, compact, type, settings, baseline, referenceTicks, out var qualifiedTree))
                PublishTemplate(key, qualifiedTree!, compact);
            else if (disk.TryWrite(key, new JObject { ["json"] = compact })) { absent.Remove(key); stores++; }
            else failures++;
        }
        catch { failures++; Reject(key); }
        finally
        {
            long own = Math.Max(0, Stopwatch.GetTimestamp() - start - (templateQualificationTicks - templateBefore));
            qualificationTicks += own; budget.Charge(own);
        }
    }

    internal static bool Worthwhile(long candidateTicks, long referenceTicks) =>
        referenceTicks <= 0 || candidateTicks <= referenceTicks * 0.8;

    private bool TryPromoteTemplate(string key, string source, Type type, JsonSerializerSettings settings, object baseline,
        long referenceTicks, out JObject? parsed)
    {
        parsed = null;
        if (!budget.CanSpend() || templateAttempts.TryGet(key, out _)) return false;
        templateAttempts.Put(key, key, 1);
        long start = Stopwatch.GetTimestamp();
        try
        {
            if (!ScoCompiler.TryDocument(source, out var tree) || tree!["Changes"] is not JArray) return false;
            var template = CpReplayTape.Create(tree!, 1024 * 1024);
            if (template == null) return false;
            long candidateStart = Stopwatch.GetTimestamp();
            using var reader = template.OpenReader();
            var replayed = Newtonsoft.Json.JsonSerializer.CreateDefault(settings).Deserialize(reader, type);
            long candidateTicks = Stopwatch.GetTimestamp() - candidateStart;
            if (replayed == null || !CpJsonAdmission.ExactModelParity(baseline, replayed, type, settings))
            { templateRefused++; return false; }
            if (!Worthwhile(candidateTicks, referenceTicks))
            { economicRefusals++; return false; }
            templates.Put(key, template, template.EstimatedBytes); templateStores++;
            parsed = tree;
            return true;
        }
        catch { templateRefused++; return false; }
        finally { long elapsed = Stopwatch.GetTimestamp() - start; templateQualificationTicks += elapsed; budget.Charge(elapsed); }
    }

    private void PublishTemplate(string key, JObject parsed, string? compact = null)
    {
        // Same v4 key and envelope. An existing compact entry stays readable by
        // older builds; failure to publish leaves any prior artifact in place.
        var artifact = new JObject { ["template"] = parsed };
        if (compact != null) artifact["json"] = compact;
        if (disk.TryWrite(key, artifact)) { absent.Remove(key); stores++; templateDiskStores++; }
        else
        {
            failures++;
            if (compact != null && disk.TryWrite(key, new JObject { ["json"] = compact })) { absent.Remove(key); stores++; }
        }
    }

    private void Reject(string key, string? reason = null)
    {
        hot.Remove(key);
        templates.Remove(key);
        refused.Put(key, key, 1);
        if (reason != null) disk.RememberRejection(key, reason);
    }
    internal object Report() => new { hits, misses, absentHits, stores, templateHits, templateStores, templateDiskHits, templateDiskStores, economicRefusals, templateRefused, templateQualificationMs = templateQualificationTicks * 1000d / Stopwatch.Frequency, templates = templates.Report(), parityRefusals, deferred, failures, charsSaved,
        qualificationMs = qualificationTicks * 1000d / Stopwatch.Frequency,
        replayMs = replayTicks * 1000d / Stopwatch.Frequency, hot = hot.Report(), disk = disk.Report() };
}
