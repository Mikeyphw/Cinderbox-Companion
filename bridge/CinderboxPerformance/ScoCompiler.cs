using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using System.Diagnostics;

namespace CinderboxPerformance;

// Source-only compiler. Describes candidates, never evaluates game/custom tokens,
// rewrites a pack, or shares mutable native models. Unknown constructs are opaque.
internal static class ScoCompiler
{
    internal const string Revision = "sco-ir-v7";
    internal const int MaxChars = 2 * 1024 * 1024;
    internal const int MaxTokens = 32768;
    internal sealed record PatchNode(int Ordinal, string Action, string[] Fields, string? LiteralInclude, bool Opaque, string[]? LocalNames = null, bool Conditional = false, bool UpdateSensitive = false);
    internal sealed record Plan(string Format, PatchNode[] OrderedPatches, int Patches, int Includes, int DynamicIncludes, int Conditions,
        int ConfigFields, int DynamicTokens, int Aliases, int LocalScopes, int ConstantCandidates,
        int ConfigCandidates, int HasModCandidates, int ConsolidationCandidates, int OpaqueTokens,
        int Legacy, int UnknownActions, int UpdateSensitive, int SaveSensitive, string[] LiteralIncludes,
        ScoTokenGraph.Summary Tokens, ScoScopeGraph.Plan Scope);

    internal static Plan? Compile(string source, bool root)
    {
        if (!TryDocument(source, out var parsed) || parsed!["Changes"] is not JArray changes) return null;
        var doc = parsed!;
        // Includes have no independent config/token definitions or Format.
        if (!root && doc.Properties().Any(p => p.Name != "Changes")) return null;
        int patches = 0, includes = 0, dynamicIncludes = 0, conditions = 0, scopes = 0, constants = 0,
            configCandidates = 0, hasMod = 0, merges = 0, opaque = 0, unknown = 0, update = 0, save = 0, budget = MaxTokens;
        string format = StringValue(doc["Format"]) ?? "";
        int legacy = root && format != "2.9.0" ? 1 : 0;
        var orderedPatches = new List<PatchNode>();
        var schema = doc["ConfigSchema"] as JObject;
        var aliases = doc["AliasTokenNames"] as JObject;
        var definitions = doc["DynamicTokens"] as JArray;
        var config = new HashSet<string>(schema?.Properties().Select(p => p.Name) ?? [], StringComparer.OrdinalIgnoreCase);
        var edges = new List<string>();
        string? previousEdit = null;
        foreach (var item in changes)
        {
            if (--budget < 0) return null;
            int ordinal = orderedPatches.Count;
            if (item is not JObject p) { orderedPatches.Add(new(ordinal, "", [], null, true)); unknown++; previousEdit = null; continue; }
            patches++;
            string action = StringValue(p["Action"]) ?? "";
            if (p["LocalTokens"] is JObject) scopes++;
            if (p["Update"] != null) update++;
            if (p["When"] is JObject when)
                foreach (var cond in when.Properties())
                {
                    conditions++;
                    // Exact simple keys only. Includes can inherit config definitions,
                    // so missing lexical evidence is never a negative decision.
                    if (config.Contains(cond.Name) && cond.Value is JValue) configCandidates++;
                    if (cond.Name.Equals("HasMod", StringComparison.OrdinalIgnoreCase) &&
                        cond.Value.Type == JTokenType.String && !((string)cond.Value!).Contains("{{")) hasMod++;
                }
            string? literal = null;
            if (action.Equals("Include", StringComparison.OrdinalIgnoreCase))
            {
                includes++;
                string? path = p["FromFile"]?.Type == JTokenType.String ? (string?)p["FromFile"] : null;
                if (path != null && !path.Contains("{{") && !path.Contains("}}") && !path.Contains(',') &&
                    IsLiteralRelative(path)) { literal = path.Replace('\\', '/'); if (edges.Count < 4096) edges.Add(literal); }
                else dynamicIncludes++;
            }
            else if (!(action.Equals("Load", StringComparison.OrdinalIgnoreCase) ||
                action.Equals("EditData", StringComparison.OrdinalIgnoreCase) ||
                action.Equals("EditImage", StringComparison.OrdinalIgnoreCase) ||
                action.Equals("EditMap", StringComparison.OrdinalIgnoreCase))) unknown++;
            // Count only narrow candidate shapes, not proof of equivalence. Never
            // remove HasMod guards, rewrite random seeds, or reorder patch effects.
            foreach (string field in new[] { "Target", "FromFile" })
                if (p[field]?.Type == JTokenType.String &&
                    IsSimpleModId((string)p[field]!)) constants++;
            string? edit = action.Equals("EditData", StringComparison.OrdinalIgnoreCase) &&
                p["Target"]?.Type == JTokenType.String && p["Entries"] is JObject &&
                p.Properties().All(x => x.Name is "Action" or "Target" or "Entries" or "LogName") &&
                !((string)p["Target"]!).Contains("{{") ? (string?)p["Target"] : null;
            if (edit != null && edit == previousEdit) merges++;
            previousEdit = edit;
            orderedPatches.Add(new(ordinal, action, p.Properties().Select(x => x.Name).ToArray(), literal, true,
                (p["LocalTokens"] as JObject)?.Properties().Select(x => x.Name).ToArray() ?? [],
                p["When"] != null, p["Update"] != null));
            foreach (var v in p.DescendantsAndSelf())
            {
                if (--budget < 0) return null;
                if (v is JProperty k && HasOpaqueToken(k.Name)) opaque++;
                if (v is JValue { Type: JTokenType.String } s && HasOpaqueToken((string)s!)) opaque++;
            }
        }
        if (doc["CustomLocations"] != null) save++;
        return new(format, orderedPatches.ToArray(), patches, includes, dynamicIncludes, conditions, config.Count, definitions?.Count ?? 0,
            aliases?.Count ?? 0, scopes, constants, configCandidates, hasMod, merges, opaque, legacy,
            unknown, update, save, edges.ToArray(), ScoTokenGraph.Analyze(doc), ScoScopeGraph.Compile(doc, root));
    }

    // Do not coerce date-shaped strings, and refuse duplicate properties instead
    // of guessing which value native CP would use. Unknown formats stay opaque.
    internal static bool TryDocument(string source, out JObject? doc)
    {
        doc = null;
        if (source.Length > MaxChars) return false;
        try
        {
            using var reader = new JsonTextReader(new StringReader(source)) { MaxDepth = 64, DateParseHandling = DateParseHandling.None };
            var token = JToken.Load(reader, new JsonLoadSettings { DuplicatePropertyNameHandling = DuplicatePropertyNameHandling.Error,
                CommentHandling = CommentHandling.Ignore, LineInfoHandling = LineInfoHandling.Ignore });
            while (reader.Read()) if (reader.TokenType != JsonToken.Comment) return false;
            doc = token as JObject;
            return doc != null;
        }
        catch (JsonException) { return false; }
    }

    internal static string? Compact(string source)
    {
        try
        {
            // Validate strict JSON/JSONC first; nonstandard Json.NET syntax stays native.
            using var parsed = System.Text.Json.JsonDocument.Parse(source, new System.Text.Json.JsonDocumentOptions
            { AllowTrailingCommas = true, CommentHandling = System.Text.Json.JsonCommentHandling.Skip, MaxDepth = 64 });
            var output = new System.Text.StringBuilder(source.Length);
            bool quoted = false;
            for (int i = 0; i < source.Length; i++)
            {
                char c = source[i];
                if (quoted)
                {
                    output.Append(c);
                    if (c == '\\' && i + 1 < source.Length) output.Append(source[++i]);
                    else if (c == '"') quoted = false;
                }
                else if (c == '"') { quoted = true; output.Append(c); }
                else if (c == '/' && i + 1 < source.Length && source[i + 1] is '/' or '*')
                {
                    // Preserve comment contents and their terminating newline.
                    int start = i;
                    if (source[i + 1] == '/')
                        while (i + 1 < source.Length && source[i] is not ('\r' or '\n')) i++;
                    else
                    {
                        int end = source.IndexOf("*/", i + 2, StringComparison.Ordinal);
                        if (end < 0) return null;
                        i = end + 1;
                    }
                    output.Append(source, start, i - start + 1);
                }
                else if (c is not (' ' or '\t' or '\r' or '\n')) output.Append(c);
            }
            return output.ToString();
        }
        catch (System.Text.Json.JsonException) { return null; }
        catch (ArgumentException) { return null; }
    }

    private static string? StringValue(JToken? token) => token?.Type == JTokenType.String ? (string?)token : null;

    internal static bool IsLiteralRelative(string path) => !string.IsNullOrWhiteSpace(path) &&
        !Path.IsPathRooted(path) && !path.Contains(':') && !path.Contains('\0') &&
        !path.Replace('\\', '/').Split('/').Any(x => x is ".." or "." or "") &&
        path.EndsWith(".json", StringComparison.OrdinalIgnoreCase);

    private static bool IsSimpleModId(string s)
    {
        const string literal = "{{ModId}}";
        int index = s.IndexOf(literal, StringComparison.OrdinalIgnoreCase);
        if (index < 0) return false;
        string remaining = s.Remove(index, literal.Length);
        return !remaining.Contains('{') && !remaining.Contains('}') && !remaining.Contains(',');
    }

    // A flag, not a lexer: nested, external, random, alias and custom arguments
    // are kept opaque. Native CP retains all evaluation and validation.
    private static bool HasOpaqueToken(string s) => s.Contains("{{") && !IsSimpleModId(s);
}

// Reuses the bounded, checksummed, one-scan CP persistent-store implementation.
// Cache only immutable analysis IR, not actual content models or game values.
internal sealed class ScoPlanCache(string path)
{
    private readonly CpTokenCache store = new(path, 32L * 1024 * 1024, 4096);
    private readonly ScoRecent<string> seen = new(4096, 4096);
    private readonly ScoRecent<ScoCompiler.Plan> hot = new(256, 8L * 1024 * 1024);
    private readonly ScoRecent<string> rejected = new(4096, 4096);
    private long hits, diskHits, misses, stores, refused, elapsed, publicationFailures, decodeFailures;
    internal ScoCompiler.Plan? Get(string identity, string text, bool root)
    {
        long start = Stopwatch.GetTimestamp();
        try
        {
            if (text.Length > ScoCompiler.MaxChars) { refused++; return null; }
            string key = CpTokenCache.Key(ScoCompiler.Revision + "|" + identity + "|" + root, text);
            if (hot.TryGet(key, out var cached)) { hits++; return cached; }
            if (rejected.TryGet(key, out _) || store.TryReadRejection(key, out _)) { refused++; return null; }
            if (store.TryRead(key, out var data))
            {
                try
                {
                    string? payload = data?["plan"]?.Type == JTokenType.String ? (string)data["plan"]! : null;
                    var result = payload == null ? null : System.Text.Json.JsonSerializer.Deserialize<ScoCompiler.Plan>(payload);
                    if (result != null && result.LiteralIncludes != null && result.Tokens != null && result.OrderedPatches != null &&
                        result.Scope?.PackSymbols != null && result.Scope.Scopes != null && result.Scope.Unresolved != null)
                    {
                        hits++; diskHits++;
                        // The IR is often larger than the source; budget the actual
                        // serialized plan plus conservative object overhead.
                        hot.Put(key, result, EstimateBytes(result, payload!.Length));
                        return result;
                    }
                }
                catch (System.Text.Json.JsonException) { }
                decodeFailures++;
            }
            misses++;
            var plan = ScoCompiler.Compile(text, root);
            if (plan == null)
            {
                refused++;
                rejected.Put(key, key, 1);
                if (text.Length >= 16384 && !store.RememberRejection(key, "token-parse")) publicationFailures++;
                return null;
            }
            // Avoid writing a cache file for every cheap one-shot document.
            bool repeated = seen.TryGet(key, out _);
            seen.Put(key, key, 1);
            if (repeated || !root || text.Length >= 16384)
            {
                // Persist an explicit typed JSON string, not reflection-created JValues
                // with boxed Int32/DateTime/etc. The CP binary cache only supports its audited types.
                try
                {
                    string payload = System.Text.Json.JsonSerializer.Serialize(plan);
                    if (store.TryWrite(key, new JObject { ["plan"] = payload })) stores++;
                    else publicationFailures++;
                    hot.Put(key, plan, EstimateBytes(plan, payload.Length));
                }
                catch (Exception) { publicationFailures++; }
            }
            return plan;
        }
        finally { elapsed += Stopwatch.GetTimestamp() - start; }
    }
    private static long EstimateBytes(ScoCompiler.Plan plan, int serializedChars) =>
        1024 + serializedChars * 2L + 160L * plan.OrderedPatches.Length + 128L * plan.Scope.Scopes.Length +
        plan.Scope.Scopes.Sum(s => 160L * s.Uses.Length + s.Uses.Sum(u => 4L * u.Definitions.Length));
    internal (long Hits, long DiskHits, long Stores, long PublicationFailures, long DecodeFailures) Statistics =>
        (hits, diskHits, stores, publicationFailures, decodeFailures);
    internal object Report() => new { hits, diskHits, misses, stores, refused, publicationFailures, decodeFailures, elapsedMs = elapsed * 1000d / Stopwatch.Frequency, hot = hot.Report(), disk = store.Report() };
}


// Observed literal path graph only: preserve repeated edges and do not assume
// missing/unobserved edges are unreachable. DFS is iterative and bounded by the
// document and edge budgets. Dynamic and scoped Include evaluation remains CP.
internal static class ScoIncludeGraph
{
    internal sealed record Summary(int Nodes, int ObservedEdges, int UnobservedEdges, int RepeatedEdges, int CyclicEdges, bool Truncated, int ExpandedOccurrences, int ScopedOccurrences, int InheritedBindings, int MaxDepth, int PackBindings, int UnresolvedBindings, int ShadowedBindings);
    internal static Summary Analyze(IReadOnlyDictionary<string, ScoCompiler.Plan> documents)
    {
        var edges = new Dictionary<string, List<string>>(StringComparer.Ordinal);
        int observed = 0, unobserved = 0, repeated = 0, cycles = 0, count = 0;
        bool truncated = false;
        foreach (var (key, plan) in documents)
        {
            string pack = key[..(key.IndexOf('|') + 1)];
            var targets = new List<string>();
            var unique = new HashSet<string>(StringComparer.Ordinal);
            foreach (string path in plan.LiteralIncludes)
            {
                if (++count > 65536) { truncated = true; break; }
                string child = pack + path;
                if (!unique.Add(child)) { repeated++; continue; }
                if (documents.ContainsKey(child)) { observed++; targets.Add(child); }
                else unobserved++;
            }
            edges[key] = targets;
            if (truncated) break;
        }
        var color = new Dictionary<string, byte>(StringComparer.Ordinal);
        foreach (var node in edges.Keys)
        {
            if (color.ContainsKey(node)) continue;
            var stack = new Stack<(string Node, int Next)>();
            color[node] = 1; stack.Push((node, 0));
            while (stack.TryPop(out var f))
            {
                if (!edges.TryGetValue(f.Node, out var children) || f.Next >= children.Count)
                { color[f.Node] = 2; continue; }
                stack.Push((f.Node, f.Next + 1));
                string child = children[f.Next];
                if (color.TryGetValue(child, out byte state)) { if (state == 1) cycles++; continue; }
                color[child] = 1; stack.Push((child, 0));
            }
        }
        int occurrences = 0, scoped = 0, inherited = 0, maxDepth = 0, packBindings = 0, unresolvedBindings = 0, shadowed = 0;
        // Expand observed literal occurrences separately, including identical
        // child templates reached through different LocalTokens/When scopes.
        // This is metadata, not a flattened patch list or an evaluation result.
        void Expand(string key, HashSet<string> ancestry, HashSet<string> parentNames, int depth,
            bool ancestorConditional, HashSet<string> packNames, Dictionary<string, ScoScopeGraph.Alias> aliases)
        {
            if (depth > 64 || occurrences >= 65536) { truncated = true; return; }
            if (!documents.TryGetValue(key, out var plan) || !ancestry.Add(key)) return;
            maxDepth = Math.Max(maxDepth, depth);
            string pack = key[..(key.IndexOf('|') + 1)];
            foreach (var patch in plan.OrderedPatches)
            {
                if (patch.LiteralInclude == null) continue;
                string child = pack + patch.LiteralInclude;
                if (!documents.TryGetValue(child, out var childPlan)) continue;
                if (++occurrences > 65536) { truncated = true; break; }
                var names = new HashSet<string>(parentNames, StringComparer.OrdinalIgnoreCase);
                foreach (string local in patch.LocalNames ?? [])
                {
                    if (names.Count >= 512) { truncated = true; break; }
                    if (!names.Add(local)) shadowed++;
                }
                bool conditional = ancestorConditional || patch.Conditional || patch.UpdateSensitive;
                if (names.Count > 0 || conditional) scoped++;
                foreach (string reference in childPlan.Scope.Unresolved)
                {
                    if (names.Contains(reference)) { inherited++; continue; }
                    aliases.TryGetValue(reference, out var alias);
                    if (alias?.Opaque == true) { unresolvedBindings++; continue; }
                    string target = alias?.Target ?? reference;
                    if (packNames.Contains(target)) packBindings++;
                    else unresolvedBindings++;
                }
                Expand(child, ancestry, names, depth + 1, conditional, packNames, aliases);
                if (occurrences >= 65536) break;
            }
            ancestry.Remove(key);
        }
        foreach (string key in documents.Keys.Where(k => k.EndsWith("|content.json", StringComparison.OrdinalIgnoreCase)))
        {
            var symbols = documents[key].Scope.PackSymbols;
            var names = new HashSet<string>(symbols.Config.Concat(symbols.Dynamic), StringComparer.OrdinalIgnoreCase);
            var aliases = new Dictionary<string, ScoScopeGraph.Alias>(StringComparer.OrdinalIgnoreCase);
            foreach (var alias in symbols.Aliases) aliases.TryAdd(alias.Name, alias);
            Expand(key, new(StringComparer.Ordinal), new(StringComparer.OrdinalIgnoreCase), 0, false, names, aliases);
            if (occurrences >= 65536) break;
        }
        return new(documents.Count, observed, unobserved, repeated, cycles, truncated, occurrences, scoped, inherited, maxDepth, packBindings, unresolvedBindings, shadowed);
    }
}


internal static class ScoTokenGraph
{
    internal sealed record Summary(int References, int Nested, int External, int UnknownOrArgumented,
        int PackConstant, int Installation, int Filesystem, int Config, int Dynamic, int Local,
        int Runtime, int Locale, int Random, int Field, int Alias, int OrderedDefinitionEdges, bool Truncated);
    internal static Summary Analyze(JObject doc)
    {
        var config = Names(doc["ConfigSchema"]);
        var aliases = Names(doc["AliasTokenNames"]);
        var ordered = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var dynamicNames = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var local = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        if (doc["DynamicTokens"] is JArray definitions)
            foreach (var def in definitions.OfType<JObject>())
                if (def["Name"]?.Type == JTokenType.String) dynamicNames.Add((string)def["Name"]!);
        int references = 0, nested = 0, external = 0, unknown = 0, constant = 0, install = 0, file = 0,
            cfg = 0, dyn = 0, loc = 0, runtime = 0, locale = 0, random = 0, field = 0, alias = 0, edges = 0;
        bool truncated = false;
        void Add(string name, bool argumented, bool inDefinition, HashSet<string> local)
        {
            if (++references > ScoCompiler.MaxTokens) { truncated = true; return; }
            if (name.Contains('/')) external++;
            else if (local.Contains(name)) loc++;
            else if (aliases.Contains(name)) alias++;
            else if (config.Contains(name)) cfg++;
            else if (dynamicNames.Contains(name)) { dyn++; if (inDefinition && ordered.Contains(name)) edges++; }
            else if (name.Equals("ModId", StringComparison.OrdinalIgnoreCase)) constant++;
            else if (name.Equals("HasMod", StringComparison.OrdinalIgnoreCase)) install++;
            else if (name.Equals("HasFile", StringComparison.OrdinalIgnoreCase) || name.Equals("FirstValidFile", StringComparison.OrdinalIgnoreCase)) file++;
            else if (name.Equals("Language", StringComparison.OrdinalIgnoreCase) || name.Equals("i18n", StringComparison.OrdinalIgnoreCase)) locale++;
            else if (name.Equals("Random", StringComparison.OrdinalIgnoreCase)) random++;
            else if (new[] { "Target", "TargetPathOnly", "TargetWithoutPath", "FromFile" }.Contains(name, StringComparer.OrdinalIgnoreCase)) field++;
            else if (new[] { "Season", "Day", "Year", "Time", "LocationName", "Weather", "PlayerName", "HasValue" }.Contains(name, StringComparer.OrdinalIgnoreCase)) runtime++;
            else unknown++;
            if (argumented) unknown++;
        }
        void Scan(string text, bool inDefinition, bool conditionKey, HashSet<string> local)
        {
            if (truncated) return;
            // Recognize lexical names only. Never interpret custom separators,
            // escaped syntax or nested value arguments as known constants.
            if (conditionKey)
            {
                int stop = text.IndexOfAny([':', '|', '{', '}']);
                Add((stop < 0 ? text : text[..stop]).Trim(), stop >= 0, inDefinition, local);
            }
            int depth = 0;
            for (int i = 0; i + 1 < text.Length && !truncated; i++)
            {
                if (text[i] == '{' && text[i + 1] == '{')
                {
                    if (++depth > 1) nested++;
                    int start = i + 2, end = start;
                    while (end < text.Length && text[end] is not (':' or '|' or '{' or '}')) end++;
                    if (end > start) Add(text[start..end].Trim(), end < text.Length && text[end] != '}', inDefinition, local);
                    i++;
                }
                else if (text[i] == '}' && text[i + 1] == '}') { depth = Math.Max(0, depth - 1); i++; }
            }
        }
        void Walk(JObject obj, bool definition)
        {
            var local = Names(obj["LocalTokens"]);
            foreach (var token in obj.DescendantsAndSelf())
            {
                if (truncated) break;
                if (token is JProperty p)
                    Scan(p.Name, definition, p.Parent?.Parent is JProperty parent && parent.Name.Equals("When", StringComparison.OrdinalIgnoreCase), local);
                if (token is JValue { Type: JTokenType.String } v) Scan((string)v!, definition, false, local);
            }
        }
        if (doc["DynamicTokens"] is JArray defs)
            foreach (var def in defs.OfType<JObject>())
            {
                Walk(def, true);
                if (def["Name"]?.Type == JTokenType.String) ordered.Add((string)def["Name"]!);
            }
        if (doc["Changes"] is JArray changes)
            foreach (var p in changes.OfType<JObject>()) Walk(p, false);
        return new(references, nested, external, unknown, constant, install, file, cfg, dyn, loc,
            runtime, locale, random, field, alias, edges, truncated);
    }
    private static HashSet<string> Names(JToken? token) => new((token as JObject)?.Properties().Select(p => p.Name) ?? [], StringComparer.OrdinalIgnoreCase);
}

// Bounded access-order memory cache; repeat history evicts individual cold keys
// instead of periodically dropping the entire admission history.
internal sealed class ScoRecent<T>(int maxEntries, long maxBytes, int adaptiveMaxEntries = 0) where T : class
{
    private sealed record Entry(T Value, long Bytes, LinkedListNode<string> Node);
    private readonly Dictionary<string, Entry> map = new(StringComparer.Ordinal);
    private readonly LinkedList<string> order = new();
    private long bytes, evictions, growths;
    private int capacity = maxEntries;

    internal bool TryGet(string key, out T? value)
    {
        value = null;
        if (!map.TryGetValue(key, out var entry)) return false;
        order.Remove(entry.Node); order.AddLast(entry.Node);
        value = entry.Value; return true;
    }
    internal void Remove(string key)
    {
        if (!map.Remove(key, out var entry)) return;
        bytes -= entry.Bytes; order.Remove(entry.Node);
    }
    internal void Clear() { map.Clear(); order.Clear(); bytes = 0; }
    internal void Put(string key, T value, long size)
    {
        Remove(key);
        if (size > maxBytes || size < 1 || maxEntries < 1) return;
        if (map.Count >= capacity && capacity < adaptiveMaxEntries && bytes <= maxBytes - size)
        { capacity = Math.Min(adaptiveMaxEntries, Math.Max(capacity + 1, capacity * 2)); growths++; }
        while (map.Count >= capacity || bytes + size > maxBytes)
        { Remove(order.First!.Value); evictions++; }
        map.Add(key, new(value, size, order.AddLast(key))); bytes += size;
    }
    internal object Report() => new { entries = map.Count, bytes, evictions, maxEntries, maxBytes, capacity, adaptiveMaxEntries, growths };
}
