using System.Reflection;

namespace CinderboxPerformance;

// Signatures audited on the specific native source revision. Every prospective
// observer is checked independently; changed overloads refuse rather than guess.
internal static class CpNativeObserverShape
{
    private static readonly Dictionary<string, (string Result, string[] Parameters)> Shapes = new()
    {
        ["patch-context"] = ("Boolean", ["IContext"]),
        ["data-edits"] = ("Void", ["IKeyValueEditor", "Char", "Action`2"]),
        ["map-merge"] = ("Boolean", ["Map", "IAssetDataForMap", "String&"]),
        ["map-warps"] = ("Void", ["Map", "IManagedTokenString[]", "IDictionary`2&", "String"]),
        ["image-source"] = ("Void", ["String", "Int32&", "Int32&", "IRawTextureData&", "Texture2D&"]),
        ["include"] = ("Void", []),
        ["asset-dispatch"] = ("Void", ["AssetRequestedEventArgs", "Boolean"]),
        ["context-update"] = ("Void", ["IGameContentHelper", "IInvariantSet", "ContextUpdateType"]),
        ["condition"] = ("Boolean", ["IContext"]),
        ["token-text"] = ("Boolean", ["IContext", "TokenStringPart", "ContextualState", "String&"])
    };
    internal static bool Matches(MethodInfo method, string phase) => Shapes.TryGetValue(phase, out var shape) &&
        !method.IsStatic && !method.IsGenericMethod && !method.ContainsGenericParameters && method.GetMethodBody() != null &&
        method.ReturnType.Name == shape.Result && method.GetParameters().Select(p => p.ParameterType.Name).SequenceEqual(shape.Parameters);
}
