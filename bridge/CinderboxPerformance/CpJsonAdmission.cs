using System.Reflection;
using System.Runtime.Serialization;
using Newtonsoft.Json;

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
