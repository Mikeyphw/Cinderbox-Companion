using System.Reflection;
using System.Runtime.CompilerServices;
using CinderboxPerformance;

internal static class Alpha18Tests
{
    private static void Check(bool ok,string why) { if (!ok) throw new Exception("alpha18: "+why); }
    [MethodImpl(MethodImplOptions.NoInlining)] private static void A() { }
    [MethodImpl(MethodImplOptions.NoInlining)] private static void B() { }
    [MethodImpl(MethodImplOptions.NoInlining)] private static void CallsA() => A();
    private static MethodInfo Method(string name) => typeof(Alpha18Tests).GetMethod(name,BindingFlags.Static|BindingFlags.NonPublic)!;

    internal static void Run()
    {
        var ledger = new SvoJitLedger(2);
        int calls = 0;
        Action<RuntimeMethodHandle> compile = _ => Interlocked.Increment(ref calls);
        var a = Method(nameof(A)); var b = Method(nameof(B));
        Check(ledger.PrepareSpeculative(a,default,compile) == SvoJitLedger.Result.Prepared,"worker compiles");
        ledger.PrepareNative(a.MethodHandle,compile);
        Check(calls == 1 && ledger.PrepareSpeculative(a,default,compile) == SvoJitLedger.Result.Cached,"native and worker share successes");
        try { ledger.PrepareNative(b.MethodHandle,_=>throw new InvalidOperationException()); throw new Exception("expected native throw"); }
        catch (InvalidOperationException) { }
        Check(ledger.PrepareSpeculative(b,default,compile) == SvoJitLedger.Result.Prepared,"failure isn't cached");
        Check(ledger.PrepareSpeculative(Method(nameof(CallsA)),default,compile) == SvoJitLedger.Result.Refused,"hard ledger bound");
        using var cancel = new CancellationTokenSource(); cancel.Cancel();
        Check(ledger.PrepareSpeculative(a,cancel.Token,compile) == SvoJitLedger.Result.Refused,"cancel before admission");
        Check(SvoXmlLiterals.Calls(Method(nameof(CallsA)),a,b) && !SvoXmlLiterals.Calls(b,a,b),"metadata-only call screening");

        var overlap = new SvoJitLedger();
        using var began = new ManualResetEventSlim(); using var finish = new ManualResetEventSlim();
        using var lane = new SvoBackgroundLane();
        int gameThread = Environment.CurrentManagedThreadId, workerThread = 0;
        Check(lane.TryStart(token =>
        {
            workerThread = Environment.CurrentManagedThreadId;
            overlap.PrepareSpeculative(a,token,_=> { began.Set(); finish.Wait(5000); });
        }),"one lane starts");
        try
        {
            Check(began.Wait(5000) && workerThread != gameThread,"JIT callback runs off main");
            Check(!lane.TryStart(_=>throw new Exception()),"no queued competing work");
            Check(overlap.PrepareSpeculative(a,default,compile) == SvoJitLedger.Result.Busy,"second speculative caller skips");
            int old = calls;
            overlap.PrepareNative(a.MethodHandle,compile);
            Check(calls == old+1,"native overlap does not wait on worker");
            lane.Cancel();
        }
        finally { finish.Set(); }
        Check(SpinWait.SpinUntil(()=>!lane.Busy,5000),"cancel/drain");
        Check(overlap.PrepareSpeculative(a,default,compile) == SvoJitLedger.Result.Cached,"overlap succeeds only after native completion");
        using var completed = new ManualResetEventSlim();
        Check(lane.TryStart(_=>completed.Set()) && completed.Wait(5000),"lane reusable after cancel");

        var budget = new SvoWarmupBudget();
        Check(budget.CanStart(100) && !budget.Observe(20,true,100),"fast path");
        Check(budget.Observe(100,true,100) && !budget.CanStart(200) && budget.CanStart(1100),"adaptive cooldown");
        budget.Observe(100,true,1200); budget.Observe(100,true,2400);
        Check(budget.IsOpen && !budget.CanStart(long.MaxValue),"repeated slow operations trip breaker");
        var spike = new SvoWarmupBudget();
        Check(spike.Observe(1172,false,0) && spike.IsOpen,"single long metadata spike trips breaker");

        var pool = new SvoXmlNamePool(16);
        pool.Observe(["a","b"],1); pool.BuildStep(1,1);
        pool.BuildStep(1,16,cancel.Token);
        Check(pool.Take(1).Get("a") == null,"cancelled partial table is not published");
        pool.Observe(["c"],2); pool.BuildStep(2,16);
        Check(pool.Take(1).Get("c") == null && pool.Take(2).Get("c") != null && pool.Take(2).Get("c") == null,
            "epoch invalidation and exclusive handoff");
        Console.WriteLine("Alpha.18 bounded worker, shared JIT, circuit and XML publication fixtures passed.");
    }
}
