using Newtonsoft.Json.Linq;

namespace CinderboxPerformance;

// Source-level symbolic dependencies only. References carry scope and ordered
// definition candidates; never cache a token value or infer a CP condition result.
internal static class ScoScopeGraph
{
    internal sealed record Use(string Name, string Target, string Kind, int[] Definitions, bool Opaque, string Field);
    internal sealed record Alias(string Name, string Target, bool Opaque);
    internal sealed record Symbols(string[] Config, string[] Dynamic, Alias[] Aliases);
    internal sealed record Scope(int Ordinal, string Kind, string Name, string[] Locals, Use[] Uses);
    internal sealed record Plan(Scope[] Scopes, string[] Unresolved, int References, int LocalBindings,
        int AliasBindings, int AliasCycles, int DefinitionEdges, int LocalEdges, int LexicalHits, bool Truncated, Symbols PackSymbols)
    {
        // Graph reports need only unresolved names and aggregate counts, not the full per-field plan.
        internal Plan SummaryOnly() => this with { Scopes = [] };
    }
    private sealed record Lex(string Name, bool Opaque);
    private const int Limit = 8192;
    private static readonly HashSet<string> Builtins = new(
        ["ModId", "HasMod", "HasFile", "FirstValidFile", "Language", "i18n", "Random", "Target", "TargetPathOnly",
         "TargetWithoutPath", "FromFile", "Season", "Day", "Year", "Time", "LocationName", "Weather", "PlayerName", "HasValue"],
         StringComparer.OrdinalIgnoreCase);

    internal static Plan Compile(JObject doc, bool root)
    {
        var aliases = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        var ambiguous = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var a in (doc["AliasTokenNames"] as JObject ?? new()).Properties())
            if (a.Value.Type != JTokenType.String || !aliases.TryAdd(a.Name, (string)a.Value!)) ambiguous.Add(a.Name);
        var config = Names(doc["ConfigSchema"]);
        var definitions = new Dictionary<string, List<int>>(StringComparer.OrdinalIgnoreCase);
        var scopes = new List<Scope>();
        var unresolved = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var memo = new Dictionary<(string, bool), Lex[]>();
        int references = 0, localBindings = 0, aliasBindings = 0, aliasCycles = 0, definitionEdges = 0, localEdges = 0, lexicalHits = 0;
        bool truncated = false;

        Lex[] Scan(string raw, bool condition)
        {
            if (memo.TryGetValue((raw, condition), out var cached)) { lexicalHits++; return cached; }
            var found = new List<Lex>();
            void Add(int begin, int end, bool opaque)
            {
                if (end <= begin || found.Count >= Limit) return;
                string name = raw[begin..end].Trim();
                if (name.Length == 0 || name.Length > 256) return;
                found.Add(new(name, opaque));
            }
            if (condition && !raw.TrimStart().StartsWith("{{", StringComparison.Ordinal))
            {
                int end = raw.IndexOfAny([':', '|', '{', '}']);
                Add(0, end < 0 ? raw.Length : end, end >= 0);
            }
            int depth = 0;
            for (int i = 0; i + 1 < raw.Length && found.Count < Limit; i++)
            {
                if (raw[i] == '{' && raw[i + 1] == '{')
                {
                    depth++;
                    int begin = i + 2, end = begin;
                    while (end < raw.Length && raw[end] is not (':' or '|' or '{' or '}')) end++;
                    bool complete = end + 1 < raw.Length && raw[end] == '}' && raw[end + 1] == '}';
                    Add(begin, end, !complete || depth > 1); i++;
                }
                else if (raw[i] == '}' && raw[i + 1] == '}') { depth = Math.Max(0, depth - 1); i++; }
            }
            var result = found.ToArray();
            if (memo.Count < 2048 && raw.Length <= 4096) memo[(raw, condition)] = result;
            return result;
        }

        // CP 2.9.1 ModTokenContext.ResolveAlias is a one-hop lookup.
        // Chains and cycles are not evidence of transitive native resolution.
        var aliasOpaque = new Dictionary<string, bool>(StringComparer.OrdinalIgnoreCase);
        bool OpaqueAlias(string name)
        {
            if (aliasOpaque.TryGetValue(name, out bool cached)) return cached;
            var visited = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            string target = name;
            while (aliases.TryGetValue(target, out string? next))
            {
                if (ambiguous.Contains(target) || !visited.Add(target) || visited.Count > 64 ||
                    string.IsNullOrWhiteSpace(next) || next.IndexOfAny(['{', '}', ':', '|']) >= 0) return aliasOpaque[name] = true;
                target = next.Trim();
            }
            return aliasOpaque[name] = visited.Count > 1;
        }
        Use Bind(Lex lex, HashSet<string> local, string field)
        {
            string name = lex.Name, target = name;
            bool ownVisible = field is not ("Target" or "FromFile" or "LocalTokens");
            // Native Patch.UpdateContext evaluates custom local definitions and
            // FromFile/Target using inherited context, never their own locals.
            if (ownVisible && local.Contains(target))
            { localBindings++; return new(name, target, "local", [], lex.Opaque, field); }
            if (ambiguous.Contains(target) || (aliases.ContainsKey(target) && OpaqueAlias(target)))
            { aliasCycles++; return new(name, target, "opaque-alias", [], true, field); }
            if (aliases.TryGetValue(target, out string? next))
            {
                target = next.Trim(); aliasBindings++;
                // Alias lookup happens in ModTokenContext, after local lookup.
                // Do not bind the resulting name back into patch-local context.
            }
            if (definitions.TryGetValue(target, out var candidates))
            {
                if (candidates.Count > 64) { truncated = true; return new(name, target, "opaque-dynamic", [], true, field); }
                definitionEdges += candidates.Count;
                return new(name, target, "ordered-dynamic", candidates.ToArray(), lex.Opaque, field);
            }
            if (config.Contains(target)) return new(name, target, "config", [], lex.Opaque, field);
            if (Builtins.Contains(target)) return new(name, target, "builtin", [], lex.Opaque, field);
            if (field == "LocalTokens" && local.Contains(name)) localEdges++; // inherited candidate, not a sibling binding
            if (!root)
            {
                if (unresolved.Count < 512) unresolved.Add(name);
                else if (!unresolved.Contains(name)) truncated = true;
            }
            return new(name, target, target.Contains('/') ? "external" : "unresolved", [], true, field);
        }
        static string Field(JToken token, JObject owner)
        {
            string field = "";
            for (JToken? cursor = token; cursor != null && !ReferenceEquals(cursor, owner); cursor = cursor.Parent)
                if (cursor is JProperty p) field = p.Name;
            return field.Equals("Target", StringComparison.OrdinalIgnoreCase) ? "Target" :
                field.Equals("FromFile", StringComparison.OrdinalIgnoreCase) ? "FromFile" :
                field.Equals("LocalTokens", StringComparison.OrdinalIgnoreCase) ? "LocalTokens" : field;
        }
        void Walk(JObject obj, int ordinal, string kind, string name)
        {
            if (scopes.Count >= Limit || truncated) { truncated = true; return; }
            var local = Names(obj["LocalTokens"]);
            var uses = new List<Use>();
            foreach (var token in obj.DescendantsAndSelf())
            {
                string? raw = null; bool condition = false;
                if (token is JProperty p)
                { raw = p.Name; condition = p.Parent?.Parent is JProperty parent && parent.Name.Equals("When", StringComparison.OrdinalIgnoreCase); }
                else if (token is JValue { Type: JTokenType.String } value) raw = (string)value!;
                if (raw == null || (!condition && !raw.Contains("{{", StringComparison.Ordinal))) continue;
                foreach (var lex in Scan(raw, condition))
                {
                    if (++references > Limit) { truncated = true; break; }
                    uses.Add(Bind(lex, local, Field(token, obj)));
                }
                if (truncated) break;
            }
            scopes.Add(new(ordinal, kind, name, local.ToArray(), uses.ToArray()));
        }
        if (doc["DynamicTokens"] is JArray dynamicTokens)
        {
            for (int i = 0; i < dynamicTokens.Count && !truncated; i++)
            {
                if (dynamicTokens[i] is not JObject def) continue;
                string name = def["Name"]?.Type == JTokenType.String ? (string)def["Name"]! : "";
                Walk(def, i, "definition", name);
                if (name.Length == 0) continue;
                if (!definitions.TryGetValue(name, out var entries)) definitions[name] = entries = [];
                entries.Add(i); // preserve all prior definitions, not a guessed winning value
            }
        }
        if (doc["Changes"] is JArray changes)
            for (int i = 0; i < changes.Count && !truncated; i++)
                if (changes[i] is JObject patch) Walk(patch, i, "patch", "");
        return new(scopes.ToArray(), unresolved.ToArray(), references, localBindings, aliasBindings, aliasCycles,
            definitionEdges, localEdges, lexicalHits, truncated,
            new(config.ToArray(), definitions.Keys.ToArray(),
                aliases.Select(a => new Alias(a.Key, a.Value.Trim(), OpaqueAlias(a.Key)))
                    .Concat(ambiguous.Where(a => !aliases.ContainsKey(a)).Select(a => new Alias(a, "", true))).ToArray()));
    }
    private static HashSet<string> Names(JToken? token) => new(
        (token as JObject)?.Properties().Select(p => p.Name) ?? [], StringComparer.OrdinalIgnoreCase);
}
