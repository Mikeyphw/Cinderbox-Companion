using System.Reflection;
using CinderboxConsoleBridge;
using StardewModdingAPI.Framework;

static class Program
{
    static void Check(bool value, string name)
    {
        if (!value) throw new InvalidOperationException("SC01 test failed: " + name);
    }

    static void Main()
    {
        var assembly = typeof(SCore).Assembly;
        Check(RuntimeCompatibility.Probe(typeof(object).Assembly).QueueStatus == "core_missing", "missing core");
        SCore.Configure(null);
        Check(RuntimeCompatibility.Probe(assembly).QueueStatus == "singleton_unavailable", "missing singleton");
        SCore.Configure(new SCore(null, null));
        Check(RuntimeCompatibility.Probe(assembly).QueueStatus == "queue_missing", "missing queue");
        SCore.Configure(new SCore(new object(), null));
        Check(RuntimeCompatibility.Probe(assembly).QueueStatus == "queue_signature_mismatch", "wrong queue type");

        var queue = new CommandQueue();
        SCore.Configure(new SCore(queue, new object()));
        var noCatalog = RuntimeCompatibility.Probe(assembly);
        Check(noCatalog.QueueStatus == "ready" && noCatalog.GetAll == null, "optional catalog absent");
        noCatalog.Enqueue!("help");
        Check(queue.Last == "help", "native enqueue delegate");

        SCore.Configure(new SCore(queue, new BadCatalog()));
        var broken = RuntimeCompatibility.Probe(assembly);
        Check(broken.QueueStatus == "ready" && broken.GetAll == null, "invalid catalog signature");
        SCore.Configure(new SCore(queue, new GoodCatalog()));
        var good = RuntimeCompatibility.Probe(assembly);
        Check(good.QueueStatus == "ready" && good.GetAll != null, "both capabilities");
        good.Enqueue!("help");
        Check(queue.Last == "help", "catalog-independent enqueue");

        foreach (var (exception, code) in new (Exception, string)[] {
            (new TargetInvocationException(new System.Security.SecurityException("private")), "binder_access_denied"),
            (new BridgeTransportException("android_context_unavailable"), "android_context_unavailable"),
            (new MissingMethodException("private"), "android_api_mismatch"),
            (new TypeLoadException("private"), "android_runtime_unavailable"),
            (new Exception("private"), "binder_call_failed")
        })
            Check(AndroidBinder.FailureCode(exception) == code, "bounded transport code " + code);
        Console.WriteLine("CB_SC01_RUNTIME_COMPATIBILITY_TESTS_PASS");
        ExecutionFixtures.Run(Check);
        NativeConsoleFixtures.Run(Check);
    }

    public sealed class BadCatalog { public int GetAll() => 0; }
    public sealed class GoodCatalog { public IEnumerable<string> GetAll() => ["help"]; }
}

// Synthetic SMAPI-shaped types only. The fixture cannot be bundled into the mod.
namespace StardewModdingAPI.Framework
{
    public sealed class SCore(object? queue, object? manager)
    {
        private static SCore? Instance { get; set; }
        private readonly object? RawCommandQueue = queue;
        private readonly object? CommandManager = manager;
        public static void Configure(SCore? core) => Instance = core;
    }

    public sealed class CommandQueue
    {
        public string? Last { get; private set; }
        public void Add(string command) => Last = command;
    }
}
