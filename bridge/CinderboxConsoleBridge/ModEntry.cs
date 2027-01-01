using System.Collections;
using System.Reflection;
using System.Text.Json;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace CinderboxConsoleBridge;

public sealed class ModEntry : Mod
{
    private readonly object gate = new();
    private readonly CancellationTokenSource stop = new();
    private readonly string session = Guid.NewGuid().ToString("N");
    private const string BridgeVersion = "1.4.0";
    private string queueStatus = "queue_probe_failed";
    private string catalogStatus = "unavailable";
    private string smapiAssembly = "unknown";
    private string? transportStatus;
    private Action<string>? enqueue;
    private object? manager;
    private MethodInfo? getAll;
    private long lastTick;
    private long lastCatalog;
    private long lastCatalogSent;
    private Suggestion[] catalog = [];
    private sealed record Suggestion(string name, string description);
    private sealed record Receipt(string id, string outcome);
    private readonly Queue<Receipt> receipts = new();
    private CommandExecution? execution;
    private ChatRuntime? chat;
    private NativeConsoleRuntime? nativeConsole;
    private Pending? pending;
    private string? ackId, ack;
    private readonly HashSet<string> seen = new();
    private readonly Queue<string> seenOrder = new();
    private bool enabled;
    private IModHelper? helper;

    private sealed record Pending(string Id, string Command, long Received);
    private static long Now => Environment.TickCount64;

    public override void Entry(IModHelper helper)
    {
        this.helper = helper;
        // Report a failed runtime probe over Binder too, when Binder itself is available.
        // The queue and command catalog are separate capabilities.
        try
        {
            var assembly = typeof(Mod).Assembly;
            smapiAssembly = assembly.GetName().Version?.ToString() ?? "unknown";
            var probe = RuntimeCompatibility.Probe(assembly);
            queueStatus = probe.QueueStatus;
            enqueue = probe.Enqueue;
            manager = probe.Manager;
            getAll = probe.GetAll;
            catalogStatus = getAll == null || enqueue == null ? "unavailable" : "pending";
            if (enqueue != null)
            {
                try
                {
                    helper.Events.GameLoop.UpdateTicked += OnTick;
                }
                catch { enqueue = null; queueStatus = "tick_hook_failed"; catalogStatus = "unavailable"; }
                if (enqueue != null)
                {
                    try { if (manager != null) execution = new(assembly, manager, enqueue, ReportReceipt, ReportCapability); }
                    catch { ReportCapability("parser_hook_unavailable"); }
                    try { chat = new(assembly, execution, () => catalog.Select(c => c.name), ReportCapability); }
                    catch { ReportCapability("chat_hook_unavailable"); }
                }
            }
        }
        catch { enqueue = null; queueStatus = "queue_probe_failed"; }
        try
        {
            nativeConsole = new(helper, typeof(Mod).Assembly, execution, () => catalog.Select(c => c.name),
                () => $"Queue: {queueStatus} | Execution: {ExecutionStatus} | Binder: {transportStatus ?? "pending"}",
                ReportCapability);
        }
        catch { ReportCapability("native_console_unavailable"); }
        Monitor.Log($"CB_CONSOLE_BRIDGE version={BridgeVersion} smapi_assembly={smapiAssembly} queue={queueStatus} catalog={catalogStatus} chat={ChatStatus} execution={ExecutionStatus} output={OutputStatus} native_console={NativeStatus} {nativeConsole?.MobileStatus ?? "mobile_keyboard=unavailable mobile_touch=unavailable"}",
            enqueue == null ? LogLevel.Warn : LogLevel.Info);
        _ = Task.Run(PollLoop);
    }

    private string NativeStatus => nativeConsole?.Ready == true ? "ready" : "unavailable";
    private string ChatStatus => chat?.Ready == true && execution?.Ready == true ? "ready" : "unavailable";
    private string ExecutionStatus => execution?.Ready == true ? "ready" : "unavailable";
    private string OutputStatus => execution?.OutputReady == true ? "ready" : "unavailable";

    private void ReportCapability(string code) =>
        Monitor.Log($"CB_CONSOLE_BRIDGE capability={code}", LogLevel.Warn);

    private void ReportReceipt(string id, string source, string outcome)
    {
        Monitor.Log($"CB_CONSOLE_COMMAND id={id} source={source} outcome={outcome}", LogLevel.Info);
        if (source != "companion") return;
        lock (gate)
        {
            if (receipts.Count >= 32) receipts.Dequeue();
            receipts.Enqueue(new(id, outcome));
        }
    }

    private void ReportTransport(string code)
    {
        if (transportStatus == code) return;
        transportStatus = code;
        // Fixed diagnostic identifiers only: no raw exceptions, paths or command arguments.
        Monitor.Log($"CB_CONSOLE_BRIDGE transport={code}", code == "reachable" ? LogLevel.Info : LogLevel.Warn);
    }

    private void OnTick(object? sender, UpdateTickedEventArgs e)
    {
        if (enqueue == null || stop.IsCancellationRequested) return;
        lock (gate)
        {
            lastTick = Now;
            execution?.Expire();
            if (getAll != null && (enabled || chat?.Ready == true || nativeConsole?.IsOpen == true) && (Now - lastCatalog > 10_000 || lastCatalog == 0))
            {
                try
                {
                    var entries = new List<Suggestion>();
                    int budget = 0;
                    foreach (var item in (IEnumerable)getAll!.Invoke(manager, null)!)
                    {
                        var type = item.GetType();
                        string name = (string?)type.GetProperty("Name")?.GetValue(item) ?? "";
                        string doc = (string?)type.GetProperty("Documentation")?.GetValue(item) ?? "";
                        if (name.Length is 0 or > 128) continue;
                        doc = doc[..Math.Min(doc.Length, 160)];
                        // Bound the worst-case JSON escaping size, not just the input count.
                        budget += (name.Length + doc.Length) * 6 + 64;
                        if (budget > 48_000 || entries.Count >= 512) break;
                        entries.Add(new(name, doc));
                    }
                    catalog = entries.ToArray(); lastCatalog = Now; catalogStatus = "ready";
                }
                catch { catalog = []; lastCatalog = Now; catalogStatus = "unavailable"; }
            }
            if (pending is not { } request) return;
            pending = null;
            ackId = request.Id;
            ack = "rejected";
            if (!enabled || Now - request.Received > 3_000) { ReportReceipt(request.Id, "companion", "expired"); return; }
            try
            {
                if (execution?.Ready == true)
                {
                    if (!execution.Submit(request.Id, "companion", request.Command)) return;
                }
                else
                {
                    // Preserve the original transport when execution tracking is unsupported.
                    enqueue(request.Command);
                    ReportReceipt(request.Id, "companion", "queued_untracked");
                }
                ack = "queued";
                Monitor.Log("Companion command accepted by SMAPI queue.", LogLevel.Trace);
            }
            catch (Exception ex) { Monitor.Log("Companion queue rejected: " + ex.GetType().Name, LogLevel.Warn); }
        }
    }

    private async Task PollLoop()
    {
        while (!stop.IsCancellationRequested)
        {
            int delay = 400;
            try
            {
                string request;
                string? sentAck;
                bool sendCatalog;
                Receipt? sentReceipt;
                lock (gate) {
                    sentAck = ackId;
                    sentReceipt = receipts.TryPeek(out var head) ? head : null;
                    sendCatalog = lastCatalogSent == 0 || Now - lastCatalogSent > 5_000;
                    request = JsonSerializer.Serialize(new {
                        version = 1, session, ready = enqueue != null && lastTick != 0 && Now - lastTick < 2_000 && pending == null,
                        bridge = new { version = BridgeVersion, smapiAssembly, queue = queueStatus, catalog = catalogStatus, chat = ChatStatus, execution = ExecutionStatus, output = OutputStatus, nativeConsole = NativeStatus },
                        catalog = sendCatalog && catalogStatus == "ready" ? catalog : null, ackId, ack,
                        resultId = sentReceipt?.id, result = sentReceipt?.outcome
                    });
                }
                using var reply = JsonDocument.Parse(AndroidBinder.Poll(request));
                var root = reply.RootElement;
                if (root.GetProperty("version").GetInt32() != 1) throw new BridgeTransportException("protocol_mismatch");
                bool replyEnabled = root.GetProperty("enabled").GetBoolean();
                ReportTransport("reachable");
                lock (gate)
                {
                    enabled = replyEnabled && enqueue != null;
                    if (sendCatalog && enabled) lastCatalogSent = Now;
                    if (ackId == sentAck) ackId = ack = null;
                    if (sentReceipt != null && receipts.TryPeek(out var head) && ReferenceEquals(head, sentReceipt)) receipts.Dequeue();
                    if (!enabled) { pending = null; lastCatalogSent = 0; delay = 2_000; }
                    else if (root.TryGetProperty("id", out var idValue) && root.TryGetProperty("command", out var commandValue))
                    {
                        string id = idValue.GetString() ?? "", command = commandValue.GetString() ?? "";
                        if (Guid.TryParse(id, out _) && seen.Add(id))
                        {
                            seenOrder.Enqueue(id);
                            if (seenOrder.Count > 256) seen.Remove(seenOrder.Dequeue());
                            if (pending == null && command.Length is > 0 and <= 1024 && !command.Any(char.IsControl))
                                pending = new(id, command, Now);
                            else { ackId = id; ack = "rejected"; }
                        }
                    }
                }
            }
            catch (Exception error)
            {
                lock (gate) { enabled = false; pending = null; lastCatalogSent = 0; }
                ReportTransport(error is JsonException or KeyNotFoundException ? "protocol_mismatch" : AndroidBinder.FailureCode(error));
                delay = 3_000;
            }
            try { await Task.Delay(delay, stop.Token).ConfigureAwait(false); }
            catch (OperationCanceledException) { break; }
        }
    }

    protected override void Dispose(bool disposing)
    {
        if (!disposing) return;
        stop.Cancel();
        nativeConsole?.Dispose();
        chat?.Dispose();
        execution?.Dispose();
        if (helper != null) helper.Events.GameLoop.UpdateTicked -= OnTick;
        lock (gate) { enabled = false; pending = null; }
    }
}
