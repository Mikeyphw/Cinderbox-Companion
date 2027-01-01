namespace CinderboxPerformance;

// Adaptive per-session breaker for optional speculative work. A slow native
// compiler call cannot be cancelled in flight; back off before admitting more.
internal sealed class SvoWarmupBudget
{
    private int open, slowJits, slowMetadata, cooldowns;
    private long nextSlice;
    internal bool IsOpen => Volatile.Read(ref open) != 0;
    internal bool CanStart(long now) => !IsOpen && now >= Interlocked.Read(ref nextSlice);
    internal void Trip() => Volatile.Write(ref open,1);
    internal bool Observe(double milliseconds, bool isJit, long now)
    {
        if (milliseconds <= (isJit ? 50 : 100)) return false;
        int count = isJit ? Interlocked.Increment(ref slowJits) : Interlocked.Increment(ref slowMetadata);
        Interlocked.Increment(ref cooldowns);
        Interlocked.Exchange(ref nextSlice,now+Math.Clamp((long)(milliseconds*8),1000,10000));
        if (milliseconds > 250 || count >= 3) Trip();
        return true;
    }
    internal object Report() => new { open = IsOpen, slowJits, slowMetadata, cooldowns, nextSlice = Interlocked.Read(ref nextSlice) };
}
