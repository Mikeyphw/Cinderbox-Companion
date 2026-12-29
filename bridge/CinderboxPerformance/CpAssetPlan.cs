using System.Globalization;
using System.Text;
using Newtonsoft.Json.Linq;

namespace CinderboxPerformance;

// An eligible patch's ordered postimage delta, not the final SMAPI asset.
// Only its relevant preimages participate in the key; unrelated entries
// and prior/subsequent mods' edits are never overwritten by a cached snapshot.
internal sealed class CpAssetPlan
{
    internal sealed record RecordEdit(string Key, string? Value); // null = remove
    internal sealed record FieldEdit(string Key, int Index, string Value);
    private sealed record Group(string Key, bool HadValue, string? Before, string? RecordValue, FieldEdit[] Fields);
    private readonly Group[] groups;
    private readonly char delimiter;
    internal string Key { get; }

    private CpAssetPlan(string key, Group[] groups, char delimiter)
    { Key = key; this.groups = groups; this.delimiter = delimiter; }

    internal static CpAssetPlan? Create(string identity, Dictionary<string, string> data,
        IReadOnlyList<RecordEdit> records, IReadOnlyList<FieldEdit> fields, char delimiter)
    {
        if (data.GetType() != typeof(Dictionary<string, string>) ||
            (data.Comparer != EqualityComparer<string>.Default && data.Comparer != StringComparer.Ordinal) ||
            (records.Count == 0) == (fields.Count == 0) || records.Count + fields.Count > 4096) return null;
        var groups = new List<Group>();
        var keys = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        // Only one record edit per key; reproduce CP's mutation order exactly.
        foreach (var edit in records)
        {
            if (!keys.Add(edit.Key)) return null;
            bool found = data.TryGetValue(edit.Key, out string? before);
            if (found && before == null) return null;
            groups.Add(new(edit.Key, found, before, edit.Value, []));
        }
        // CP groups field edits ignoring case. Refuse case aliases rather than
        // accidentally target the wrong ordinal dictionary entry.
        foreach (var group in fields.GroupBy(f => f.Key, StringComparer.OrdinalIgnoreCase))
        {
            if (!data.TryGetValue(group.Key, out string? before) || before == null) return null;
            var edits = group.ToArray();
            int count = 1;
            foreach (char c in before) if (c == delimiter) count++;
            if (edits.Any(f => f.Key != group.Key || f.Index < 0 || f.Index >= count)) return null;
            groups.Add(new(group.Key, true, before, null, edits));
        }
        // Length-prefix every value (including null vs empty) to hash exact
        // UTF-16 without ambiguity or normalization. Bound work/entry size.
        var fingerprint = new StringBuilder();
        bool Add(string? value)
        {
            if (value != null && value.Length > CpTokenCache.MaxSourceChars) return false;
            if (fingerprint.Length + (long)(value?.Length ?? 0) + 16 > CpTokenCache.MaxSourceChars) return false;
            fingerprint.Append(value == null ? "-1:" : value.Length.ToString(CultureInfo.InvariantCulture) + ":").Append(value);
            return true;
        }
        if (!Add(identity) || !Add(delimiter.ToString()) || !Add(records.Count == 0 ? "fields" : "records") ||
            !Add(data.Comparer == StringComparer.Ordinal ? "ordinal" : "default-ordinal")) return null;
        foreach (var group in groups)
        {
            if (!Add(group.Key) || !Add(group.HadValue ? "present" : "missing") || !Add(group.Before) ||
                !Add(group.RecordValue) || !Add(group.Fields.Length.ToString(CultureInfo.InvariantCulture))) return null;
            foreach (var field in group.Fields)
                if (!Add(field.Index.ToString(CultureInfo.InvariantCulture)) || !Add(field.Value)) return null;
        }
        return new(CpTokenCache.Key("CP05-patch-delta-v1", fingerprint.ToString()), groups.ToArray(), delimiter);
    }

    private string? Expected(Group group)
    {
        if (group.Fields.Length == 0) return group.RecordValue;
        string[] parts = group.Before!.Split(delimiter);
        foreach (var field in group.Fields) parts[field.Index] = field.Value;
        return string.Join(delimiter, parts);
    }

    // Admit only the actual postimage from a warning-free original CP invocation,
    // after checking it against the restricted, deterministic operation semantics.
    internal JObject? Observe(Dictionary<string, string> data)
    {
        var ops = new JArray();
        foreach (var group in groups)
        {
            string? value = Expected(group);
            bool present = data.TryGetValue(group.Key, out string? actual);
            if (present != (value != null) || (present && !string.Equals(value, actual, StringComparison.Ordinal))) return null;
            ops.Add(new JObject { ["key"] = group.Key, ["value"] = value == null ? JValue.CreateNull() : new JValue(actual) });
        }
        return new JObject { ["ops"] = ops };
    }

    // Validate the entire cached payload and every live preimage before applying
    // any mutation. Never fallback after a partial application.
    internal RecordEdit[]? PrepareReplay(Dictionary<string, string> data, JToken token)
    {
        if (token is not JObject obj || obj.Count != 1 || obj["ops"] is not JArray ops || ops.Count != groups.Length) return null;
        var results = new RecordEdit[groups.Length];
        for (int i = 0; i < groups.Length; i++)
        {
            Group group = groups[i];
            if (data.TryGetValue(group.Key, out string? current) != group.HadValue || current != group.Before) return null;
            if (ops[i] is not JObject item || item.Count != 2 || item["key"] is not JValue { Type: JTokenType.String, Value: string key } ||
                key != group.Key || item["value"] is not JValue value || value.Type is not (JTokenType.String or JTokenType.Null)) return null;
            string? output = value.Value as string;
            if (group.Fields.Length == 0 && output != group.RecordValue || group.Fields.Length != 0 && output == null) return null;
            results[i] = new(key, output);
        }
        return results;
    }

    internal static void Apply(Dictionary<string, string> data, RecordEdit[] edits)
    {
        foreach (var edit in edits)
            if (edit.Value == null) data.Remove(edit.Key);
            else data[edit.Key] = edit.Value;
    }
}
