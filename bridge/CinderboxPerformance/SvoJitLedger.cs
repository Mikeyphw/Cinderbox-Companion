using System.Reflection;
using System.Runtime.CompilerServices;

namespace CinderboxPerformance;

// Shared per-process admission for the exact single-handle native callsites.
// Native callers are never made to wait for our worker. When a native caller
// overlaps an in-flight speculative JIT it retains native semantics; the CLR
// may itself serialize compilation. Never publish success on an exception.
internal sealed class SvoJitLedger(int capacity = 4096)
{
    private readonly object gate = new();
    private readonly Dictionary<RuntimeMethodHandle, bool> entries = [];
    private long hits, native, background, overlaps, failures, refused;
    internal enum Result { Prepared, Cached, Busy, Refused }
    private static bool Eligible(MethodBase? method) => method != null && !method.IsGenericMethod
        && !method.Module.Assembly.IsCollectible && method.DeclaringType?.IsGenericType == false;
    private int Begin(RuntimeMethodHandle handle)
    {
        lock (gate)
        {
            if (entries.TryGetValue(handle, out bool ready)) return ready ? 1 : 2;
            if (entries.Count >= capacity) return 3;
            entries.Add(handle, false); return 0;
        }
    }
    private void Finish(RuntimeMethodHandle handle, bool success, bool owns)
    {
        lock (gate)
        {
            if (!entries.ContainsKey(handle)) return;
            if (success) entries[handle] = true;
            else if (owns && !entries[handle]) entries.Remove(handle);
        }
    }

    internal void PrepareNative(RuntimeMethodHandle handle, Action<RuntimeMethodHandle>? prepare = null)
    {
        prepare ??= RuntimeHelpers.PrepareMethod;
        bool eligible = false;
        try { eligible = Eligible(MethodBase.GetMethodFromHandle(handle)); } catch { }
        if (!eligible) { prepare(handle); Interlocked.Increment(ref native); return; }
        int state = Begin(handle);
        if (state == 1) { Interlocked.Increment(ref hits); return; }
        if (state == 2) Interlocked.Increment(ref overlaps);
        try
        {
            prepare(handle); Interlocked.Increment(ref native);
            if (state != 3) Finish(handle,true,state == 0);
        }
        catch { Interlocked.Increment(ref failures); Finish(handle,false,state == 0); throw; }
    }

    internal Result PrepareSpeculative(MethodInfo method, CancellationToken token, Action<RuntimeMethodHandle>? prepare = null)
    {
        if (token.IsCancellationRequested || !Eligible(method)) return Result.Refused;
        var handle = method.MethodHandle;
        int state = Begin(handle);
        if (state == 1) { Interlocked.Increment(ref hits); return Result.Cached; }
        if (state == 2) { Interlocked.Increment(ref overlaps); return Result.Busy; }
        if (state == 3) { Interlocked.Increment(ref refused); return Result.Refused; }
        if (token.IsCancellationRequested) { Finish(handle,false,true); return Result.Refused; }
        try
        {
            (prepare ?? RuntimeHelpers.PrepareMethod)(handle); Interlocked.Increment(ref background);
            Finish(handle,true,true); return Result.Prepared;
        }
        catch { Interlocked.Increment(ref failures); Finish(handle,false,true); throw; }
    }

    internal object Report()
    {
        lock (gate) return new { entries = entries.Count, hits = Interlocked.Read(ref hits), native = Interlocked.Read(ref native),
            background = Interlocked.Read(ref background), overlaps = Interlocked.Read(ref overlaps),
            failures = Interlocked.Read(ref failures), refused = Interlocked.Read(ref refused) };
    }
}
