using System.Reflection;
using System.Runtime.Serialization;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;

namespace CinderboxPerformance;

// Compare only the audited serializer configurations. Never invoke a global settings
// factory, arbitrary converter, or custom resolver to decide whether caching is safe.
internal static class CpJsonAdmission
{
    // Obsolete Binder/ReferenceResolver getters can invoke custom code; the underlying
    // SerializationBinder/ReferenceResolverProvider properties are compared instead.
    private static readonly PropertyInfo[] Properties = typeof(JsonSerializerSettings)
        .GetProperties(BindingFlags.Instance | BindingFlags.Public)
        .Where(p => p.CanRead && p.GetIndexParameters().Length == 0 && p.Name is not ("Converters" or "ReferenceResolver" or "Binder"))
        .ToArray();

    private static bool Same(object? actual, object? expected) =>
        ReferenceEquals(actual, expected) ||
        // Newtonsoft exposes Context as a boxed StreamingContext struct. Compare
        // its enum and identity only; do not call arbitrary context-object Equals.
        (actual is StreamingContext a && expected is StreamingContext b &&
            a.State == b.State && ReferenceEquals(a.Context, b.Context)) ||
        (actual != null && expected != null &&
        actual.GetType() == expected.GetType() && (actual.GetType().IsPrimitive || actual.GetType().IsEnum || actual is string || actual is decimal) &&
        actual.Equals(expected));

    // JsonTextReader reads an unquoted boolean into a string as its JSON lexical
    // spelling ("true"/"false"). JTokenReader uses CLR Boolean.ToString instead.
    // Preserve typed string reads without changing raw Boolean tokens (Entries/Fields).
    internal sealed class ReplayReader(JToken token) : JTokenReader(token)
    {
        public override string? ReadAsString()
        {
            string? value = base.ReadAsString();
            if (CurrentToken is JValue { Type: JTokenType.Boolean, Value: bool flag })
            {
                value = flag ? "true" : "false";
                SetToken(JsonToken.String, value, false);
            }
            return value;
        }
    }

    // Match JsonConvert's exact ordinal serialized representation while avoiding allocation
    // of the candidate string. Never substitute a hash or structural comparison for parity.
    internal static bool ExactModelParity(object baseline, object replay, Type type, JsonSerializerSettings settings)
    {
        string expected = JsonConvert.SerializeObject(baseline, type, settings);
        var serializer = JsonSerializer.CreateDefault(settings);
        using var compare = new OrdinalWriter(expected);
        using var writer = new JsonTextWriter(compare) { Formatting = serializer.Formatting };
        serializer.Serialize(writer, replay, type);
        writer.Flush();
        return compare.Matches;
    }

    private sealed class OrdinalWriter(string expected) : TextWriter
    {
        private int offset;
        private bool mismatch;
        public override System.Text.Encoding Encoding => System.Text.Encoding.Unicode;
        public override IFormatProvider FormatProvider => System.Globalization.CultureInfo.InvariantCulture;
        internal bool Matches => !mismatch && offset == expected.Length;
        public override void Write(char value)
        {
            if (mismatch) return;
            if (offset >= expected.Length || expected[offset] != value) mismatch = true;
            else offset++;
        }
        public override void Write(string? value) => Write(value.AsSpan());
        public override void Write(char[] buffer, int index, int count) => Write(buffer.AsSpan(index, count));
        public override void Write(ReadOnlySpan<char> value)
        {
            if (mismatch) return;
            if (value.Length > expected.Length - offset || !expected.AsSpan(offset, value.Length).SequenceEqual(value)) mismatch = true;
            else offset += value.Length;
        }
    }

    // Diagnostic only. Do not substitute structural equality for exact model parity.
    internal static string Difference(string authoritative, string? candidate)
    {
        if (candidate == null) return "null-model";
        try
        {
            static JToken Read(string json)
            {
                using var r = new JsonTextReader(new StringReader(json)) { DateParseHandling = DateParseHandling.None };
                return JToken.Load(r);
            }
            return Compare(Read(authoritative), Read(candidate)) ?? "serialized-representation";
        }
        catch (JsonException) { return "diagnostic-unavailable"; }
    }

    private static string? Compare(JToken a, JToken b)
    {
        if (a.Type != b.Type) return "type-" + a.Type + "-" + b.Type;
        if (a is JObject ao && b is JObject bo)
        {
            if (ao.Count != bo.Count) return "object-count";
            using var x = ao.Properties().GetEnumerator();
            using var y = bo.Properties().GetEnumerator();
            while (x.MoveNext() && y.MoveNext())
            {
                if (x.Current.Name != y.Current.Name) return "property-order-or-name";
                var diff = Compare(x.Current.Value, y.Current.Value);
                if (diff != null) return diff;
            }
            return null;
        }
        if (a is JArray aa && b is JArray ba)
        {
            if (aa.Count != ba.Count) return "array-count";
            for (int i = 0; i < aa.Count; i++)
            {
                var diff = Compare(aa[i], ba[i]);
                if (diff != null) return diff;
            }
            return null;
        }
        return JToken.DeepEquals(a, b) ? null : "value-" + a.Type;
    }

    internal static string? Refusal(JsonSerializerSettings? actual, JsonSerializerSettings expected)
    {
        if (actual == null) return "settings-null";
        if (actual.GetType() != typeof(JsonSerializerSettings)) return "settings-subclass";
        foreach (var prop in Properties)
        {
            try
            {
                if (!Same(prop.GetValue(actual), prop.GetValue(expected))) return "settings-property:" + prop.Name;
            }
            catch { return "settings-inspection:" + prop.Name; }
        }
        if (actual.Converters.Count != expected.Converters.Count) return "converter-count";
        for (int i = 0; i < expected.Converters.Count; i++)
        {
            var a = actual.Converters[i]; var b = expected.Converters[i];
            if (a == null || a.GetType() != b.GetType()) return "converter-type:" + i;
            foreach (var prop in b.GetType().GetProperties(BindingFlags.Instance | BindingFlags.Public))
            {
                if (!prop.CanRead || prop.GetIndexParameters().Length != 0) continue;
                try
                {
                    if (!Same(prop.GetValue(a), prop.GetValue(b))) return "converter-property:" + i + ":" + prop.Name;
                }
                catch { return "converter-inspection:" + i + ":" + prop.Name; }
            }
        }
        return null;
    }
}
