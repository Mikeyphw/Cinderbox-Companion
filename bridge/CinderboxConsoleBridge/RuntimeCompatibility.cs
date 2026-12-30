using System.Collections;
using System.Reflection;

namespace CinderboxConsoleBridge;

// Only inspect the exact known SMAPI types/members. No guessed callback, command
// parser, shell or fallback execution mechanism is permitted.
internal sealed record RuntimeCompatibility(
    string QueueStatus, Action<string>? Enqueue, object? Manager, MethodInfo? GetAll)
{
    private const BindingFlags Instance = BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic;
    private const BindingFlags Static = BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic;

    internal static RuntimeCompatibility Probe(Assembly assembly)
    {
        var core = assembly.GetType("StardewModdingAPI.Framework.SCore", false);
        if (core == null) return new("core_missing", null, null, null);
        object? singleton;
        try { singleton = core.GetProperty("Instance", Static)?.GetValue(null); }
        catch { return new("singleton_unavailable", null, null, null); }
        if (singleton == null || !core.IsInstanceOfType(singleton))
            return new("singleton_unavailable", null, null, null);

        // Suggestions are optional. Their reflection failure must never disable commands.
        object? manager = null;
        MethodInfo? getAll = null;
        try
        {
            manager = core.GetField("CommandManager", Instance)?.GetValue(singleton);
            getAll = manager?.GetType().GetMethod("GetAll", Type.EmptyTypes);
            if (getAll == null || getAll.IsStatic || !typeof(IEnumerable).IsAssignableFrom(getAll.ReturnType))
                getAll = null;
        }
        catch { manager = null; getAll = null; }

        try
        {
            var queue = core.GetField("RawCommandQueue", Instance)?.GetValue(singleton);
            if (queue == null) return new("queue_missing", null, manager, getAll);
            if (queue.GetType().FullName != "StardewModdingAPI.Framework.CommandQueue")
                return new("queue_signature_mismatch", null, manager, getAll);
            var add = queue.GetType().GetMethod("Add", [typeof(string)]);
            if (add == null || add.IsStatic || add.ReturnType != typeof(void))
                return new("queue_signature_mismatch", null, manager, getAll);
            var enqueue = (Action<string>)add.CreateDelegate(typeof(Action<string>), queue);
            return new("ready", enqueue, manager, getAll);
        }
        catch { return new("queue_probe_failed", null, manager, getAll); }
    }
}
