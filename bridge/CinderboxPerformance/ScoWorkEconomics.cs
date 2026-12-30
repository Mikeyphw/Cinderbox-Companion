using System.Diagnostics;

namespace CinderboxPerformance;

// Native-first circuit breaker. A cheap operation never pays a Harmony
// inspection or cache key allocation after its bounded calibration. Expensive
// lanes must pay for both ownership verification and lookup, even on a hit.
internal sealed class ScoWorkEconomics(int sampleLimit, long minimumNativeTicks = 0)
{
    private long samples, nativeTicks, guardTicks, guardSamples, lookupTicks, lookups, bypasses;
    private int refused;
    private long Minimum => minimumNativeTicks > 0 ? minimumNativeTicks : Stopwatch.Frequency / 5000; // 0.2ms
    internal bool ShouldSample => Volatile.Read(ref refused) == 0 && Interlocked.Read(ref samples) < sampleLimit;
    internal bool ShouldAttempt => Volatile.Read(ref refused) == 0 && !ShouldSample;
    internal void ObserveNative(long ticks)
    {
        Interlocked.Add(ref nativeTicks, Math.Max(0, ticks));
        long n = Interlocked.Increment(ref samples);
        if (n >= sampleLimit && Interlocked.Read(ref nativeTicks) / n < Minimum)
            Interlocked.Exchange(ref refused, 1);
    }
    internal bool AcceptGuard(long ticks)
    {
        long total = Interlocked.Add(ref guardTicks, Math.Max(0, ticks));
        long n = Interlocked.Increment(ref guardSamples);
        // Require at least 2x native/guard margin; cache lookup must also fit.
        if (total / n >= Interlocked.Read(ref nativeTicks) / Math.Max(1, Interlocked.Read(ref samples)) / 2)
        { Interlocked.Exchange(ref refused, 2); return false; }
        return Volatile.Read(ref refused) == 0;
    }
    internal void ObserveLookup(long ticks)
    {
        long total = Interlocked.Add(ref lookupTicks, Math.Max(0, ticks));
        long n = Interlocked.Increment(ref lookups);
        if (n >= 16 && total / n + Interlocked.Read(ref guardTicks) / Math.Max(1, Interlocked.Read(ref guardSamples))
            >= Interlocked.Read(ref nativeTicks) / Math.Max(1, Interlocked.Read(ref samples)) / 2)
            Interlocked.Exchange(ref refused, 3);
    }
    internal void Bypass() => Interlocked.Increment(ref bypasses);
    internal object Report() => new { samples, nativeTicks, guardTicks, guardSamples, lookupTicks, lookups, bypasses,
        state = Volatile.Read(ref refused) switch { 1 => "native-cheap", 2 => "guard-unprofitable", 3 => "lookup-unprofitable", _ => ShouldSample ? "calibrating" : "eligible" } };
}
