using System.Reflection;
using HarmonyLib;
using StardewModdingAPI;

namespace CinderboxConsoleBridge;

// A ticket travels through SMAPI's existing raw queue. Only an issued ticket is
// substituted at the native parser; its normal quoting, lookup, screen queue,
// callback invocation, and exception handling remain authoritative.
internal sealed class CommandExecution : IDisposable
{
    private const BindingFlags Instance = BindingFlags.Instance | BindingFlags.Public | BindingFlags.NonPublic;
    private readonly Dictionary<string, Request> waiting = new();
    private readonly Harmony harmony = new("Mikeyphw.CinderboxConsoleBridge.execution");
    private readonly Action<string, string, string> receipt;
    private readonly Action<string> enqueue;
    private readonly Action<string> status;
    private readonly object manager;
    private ConstructorInfo? constructor;
    private PropertyInfo? mod, name, documentation, callback;
    private static CommandExecution? active;
    [ThreadStatic] private static Request? capture;
    internal bool Ready { get; private set; }
    internal bool OutputReady { get; private set; }

    internal sealed class Request(string id, string source, string raw, Action<string>? feedback, Func<bool>? stillLocal)
    {
        internal readonly string Id = id, Source = source, Raw = raw;
        internal readonly long Deadline = Environment.TickCount64 + 15_000;
        internal readonly Action<string>? Feedback = feedback;
        internal readonly Func<bool>? StillLocal = stillLocal;
        internal readonly List<string> Output = [];
        internal bool Truncated;
        internal int Finished;
    }

    internal CommandExecution(Assembly assembly, object manager, Action<string> enqueue,
        Action<string, string, string> receipt, Action<string> status)
    {
        this.manager = manager;
        this.enqueue = enqueue;
        this.receipt = receipt;
        this.status = status;
        try
        {
            var type = assembly.GetType("StardewModdingAPI.Framework.Command", true)!;
            var managerType = assembly.GetType("StardewModdingAPI.Framework.CommandManager", true)!;
            if (manager.GetType() != managerType || active != null) throw new InvalidOperationException();
            mod = type.GetProperty("Mod")!;
            name = type.GetProperty("Name")!;
            documentation = type.GetProperty("Documentation")!;
            callback = type.GetProperty("Callback")!;
            if (name.PropertyType != typeof(string) || documentation.PropertyType != typeof(string)
                || callback.PropertyType != typeof(Action<string, string[]>)) throw new InvalidOperationException();
            constructor = type.GetConstructor([mod.PropertyType, typeof(string), typeof(string), typeof(Action<string, string[]>)])
                ?? throw new MissingMethodException();
            var parser = managerType.GetMethod("TryParse", Instance, null,
                [typeof(string), typeof(string).MakeByRefType(), typeof(string[]).MakeByRefType(),
                    type.MakeByRefType(), typeof(int).MakeByRefType()], null);
            if (parser == null || parser.ReturnType != typeof(bool) || parser.IsStatic
                || parser.GetParameters().Skip(1).Any(p => !p.IsOut)) throw new MissingMethodException();
            active = this;
            harmony.Patch(parser, prefix: Hook(nameof(ParsePrefix)),
                postfix: Hook(nameof(ParsePostfix)),
                finalizer: Hook(nameof(ParseFinalizer)));
            Ready = true;
        }
        catch
        {
            if (active == this) { try { harmony.UnpatchAll(harmony.Id); } catch { } active = null; }
            status("parser_hook_unavailable");
            return;
        }
        try
        {
            // Only synchronous log output emitted during this callback on its
            // executing thread is eligible; no global log scraping or replay.
            var monitor = assembly.GetType("StardewModdingAPI.Framework.Monitor", true)!;
            var log = monitor.GetMethod("Log", Instance, null, [typeof(string), typeof(LogLevel)], null);
            if (log == null || log.ReturnType != typeof(void)) throw new MissingMethodException();
            harmony.Patch(log, prefix: Hook(nameof(LogPrefix)));
            OutputReady = true;
        }
        catch { status("output_hook_unavailable"); }
    }

    private static HarmonyMethod Hook(string method) =>
        new(typeof(CommandExecution).GetMethod(method, BindingFlags.Static | BindingFlags.NonPublic)!);

    // All mutation runs on the game thread, including the native parser/callback.
    internal bool Submit(string id, string source, string raw, Action<string>? feedback = null, Func<bool>? stillLocal = null)
    {
        if (!Ready || !ChatCommandCore.Valid(raw)) return false;
        Expire();
        if (waiting.Count >= 16) return false;
        string ticket = "cb_bridge_dispatch_" + Guid.NewGuid().ToString("N");
        var request = new Request(id, source, raw, feedback, stillLocal);
        waiting.Add(ticket, request);
        try { enqueue(ticket); return true; }
        catch { waiting.Remove(ticket); Finish(request, "queue_rejected"); return false; }
    }

    internal void Expire()
    {
        if (waiting.Count == 0) return;
        foreach (var item in waiting.Where(p => Environment.TickCount64 > p.Value.Deadline).ToArray())
        {
            waiting.Remove(item.Key);
            Finish(item.Value, "expired");
        }
    }

    private static void ParsePrefix(object __instance, ref string __0, out Request? __state)
    {
        __state = null;
        var self = active;
        if (self == null || !ReferenceEquals(__instance, self.manager) || __0 == null
            || !__0.StartsWith("cb_bridge_dispatch_", StringComparison.Ordinal)
            || !self.waiting.Remove(__0, out var request)) return;
        __state = request;
        __0 = request.Raw;
    }

    // Harmony's __args buffer is populated before the original runs. In
    // particular it can copy stale default values back into out parameters.
    // Use the actual managed byrefs instead; leave name/args untouched.
    private static void ParsePostfix(ref object? __3, ref int __4, ref bool __result, Request? __state)
    {
        if (__state == null || active is not { } self) return;
        if (!__result || __3 == null) { __result = false; self.Finish(__state, "parse_rejected"); return; }
        if ((__state.Source == "chat" || __state.Source == "console") && __4 != 0)
        {
            __result = false; __3 = null;
            self.Finish(__state, "screen_rejected"); return;
        }
        try
        {
            var original = __3;
            var native = (Action<string, string[]>)self.callback!.GetValue(original)!;
            Action<string, string[]> wrapped = (n, args) => self.Execute(__state, native, n, args);
            __3 = self.constructor!.Invoke([self.mod!.GetValue(original), self.name!.GetValue(original),
                self.documentation!.GetValue(original), wrapped]);
        }
        catch
        {
            __3 = null; __result = false;
            self.Finish(__state, "tracking_failed");
        }
    }

    private static Exception? ParseFinalizer(Exception? __exception, Request? __state)
    {
        if (__exception != null && __state != null) active?.Finish(__state, "parse_failed");
        return __exception;
    }

    private void Execute(Request request, Action<string, string[]> native, string command, string[] args)
    {
        if (Interlocked.CompareExchange(ref request.Finished, 1, 0) != 0) return;
        if (Environment.TickCount64 > request.Deadline) { Publish(request, "expired"); return; }
        if (request.StillLocal != null)
        {
            bool local;
            try { local = request.StillLocal(); } catch { local = false; }
            if (!local) { Publish(request, "screen_rejected"); return; }
        }
        var previous = capture;
        capture = request.Feedback != null ? request : null;
        string result = "callback_returned";
        try { native(command, args); }
        catch { result = "callback_failed"; throw; }
        finally { capture = previous; Publish(request, result); }
    }

    private static void LogPrefix(string __0)
    {
        if (capture is not { } request || string.IsNullOrWhiteSpace(__0)) return;
        if (request.Output.Count >= 6) { request.Truncated = true; return; }
        request.Output.Add(ChatCommandCore.Line(__0));
        if (__0.Length > 160) request.Truncated = true;
    }

    private void Finish(Request request, string result)
    {
        if (Interlocked.CompareExchange(ref request.Finished, 1, 0) == 0) Publish(request, result);
    }

    private void Publish(Request request, string result)
    {
        try { receipt(request.Id, request.Source, result); } catch { }
        if (request.Feedback == null) return;
        try
        {
            foreach (var line in request.Output) request.Feedback(line);
            if (request.Truncated) request.Feedback("Output shortened; see SMAPI log.");
            request.Feedback(result switch
            {
                "callback_returned" => "SMAPI command finished (see log for details).",
                "callback_failed" => "SMAPI command threw an error; see log.",
                "parse_rejected" => "SMAPI rejected the command; try /smapi help.",
                "screen_rejected" => "Local commands may only target the primary local screen.",
                "expired" => "SMAPI command expired; not retried.",
                _ => "SMAPI command could not be executed; see log."
            });
        }
        catch { status("chat_feedback_failed"); }
    }

    public void Dispose()
    {
        if (active != this) return;
        Ready = false;
        try { harmony.UnpatchAll(harmony.Id); } catch { }
        active = null;
        foreach (var request in waiting.Values) Finish(request, "expired");
        waiting.Clear();
    }
}
