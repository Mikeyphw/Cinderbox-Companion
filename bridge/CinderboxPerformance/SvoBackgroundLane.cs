namespace CinderboxPerformance;

// A single low-priority worker, no queue of tasks and no waits on the game
// thread. Cancellation is cooperative between native JIT calls (which cannot
// be interrupted safely). The worker owns its synchronization resources.
internal sealed class SvoBackgroundLane : IDisposable
{
    private readonly object gate = new();
    private readonly AutoResetEvent signal = new(false);
    private Thread? thread;
    private Action<CancellationToken>? job;
    private CancellationTokenSource? cancellation;
    private bool stopped;
    internal bool Busy { get { lock (gate) return cancellation != null; } }

    internal bool TryStart(Action<CancellationToken> action)
    {
        lock (gate)
        {
            if (stopped || cancellation != null) return false;
            cancellation = new();
            job = action;
            if (thread == null)
            {
                thread = new Thread(Loop) { IsBackground = true, Name = "Cinderbox serializer preparation" };
                try { thread.Priority = ThreadPriority.BelowNormal; } catch { }
                thread.Start();
            }
            signal.Set();
            return true;
        }
    }

    internal void Cancel()
    {
        lock (gate) cancellation?.Cancel();
    }

    private void Loop()
    {
        try
        {
            while (true)
            {
                signal.WaitOne();
                Action<CancellationToken>? work;
                CancellationTokenSource? token;
                lock (gate)
                {
                    if (stopped && job == null) return;
                    work = job; job = null; token = cancellation;
                }
                try { if (work != null && token != null && !token.IsCancellationRequested) work(token.Token); }
                catch { /* controller attributes errors; never terminate the game */ }
                finally
                {
                    lock (gate)
                    {
                        cancellation = null;
                        token?.Dispose();
                        if (stopped) signal.Set();
                    }
                }
            }
        }
        finally { signal.Dispose(); }
    }

    public void Dispose()
    {
        lock (gate)
        {
            if (stopped) return;
            stopped = true;
            cancellation?.Cancel();
            if (thread == null) signal.Dispose();
            else signal.Set();
        }
    }
}
