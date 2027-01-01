using System.Diagnostics;

namespace CinderboxPerformance;

// A rechargeable startup/steady-state budget. A rejected budget request is
// transient, never a persistent semantic rejection. No wall-clock dependence.
internal sealed class ScoAdmissionBudget(long frequency = 0, Func<long>? clock = null)
{
    private readonly long hz = frequency > 0 ? frequency : Stopwatch.Frequency;
    private readonly Func<long> now = clock ?? Stopwatch.GetTimestamp;
    private double credits;
    private bool initialized;
    private long updated;
    internal bool CanSpend()
    {
        long current = now();
        if (!initialized) { initialized = true; credits = hz / 5d; updated = current; }
        else
        {
            // At most 20 ms per second of additional qualification, with a
            // 200 ms burst and debt paid before another candidate.
            credits = Math.Min(hz / 5d, credits + Math.Max(0, current - updated) * 0.02);
            updated = current;
        }
        return credits >= hz / 1000d;
    }
    internal void Charge(long ticks) { credits -= Math.Max(0, ticks); }
}
