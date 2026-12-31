using System.Text.Json;

namespace CinderboxPerformance;

// Fixed destinations only, no unbounded report history. A failed serialization,
// size check or publication must not destroy the last successfully exported report.
internal sealed class GcoReportWriter(string modDirectory)
{
    internal const int MaxBytes = 256 * 1024;
    internal const string Folder = "gco-reports";
    internal const string IdentityFile = "gco-identity.json";
    internal const string ProfileFile = "gco-profile.json";
    private static readonly JsonSerializerOptions JsonOptions = new() { WriteIndented = true };
    private readonly string directory = Path.Combine(modDirectory, Folder);

    internal bool TryWrite(bool profile, object snapshot, out string? error)
    {
        string destination = Path.Combine(directory, profile ? ProfileFile : IdentityFile);
        string temp = destination + ".tmp";
        try
        {
            byte[] bytes = JsonSerializer.SerializeToUtf8Bytes(snapshot, JsonOptions);
            if (bytes.Length > MaxBytes)
            {
                error = "report exceeded size limit";
                return false;
            }
            Directory.CreateDirectory(directory);
            File.WriteAllBytes(temp, bytes);
            File.Move(temp, destination, overwrite: true);
            error = null;
            return true;
        }
        catch (Exception ex)
        {
            error = ex.GetType().Name;
            return false;
        }
        finally
        {
            try { File.Delete(temp); } catch { }
        }
    }
}

// Monotonic elapsed seconds supplied by the game-thread caller. No wall-clock
// dependency, timer, thread, or per-frame allocation. Attempts (even failures)
// advance the deadline; explicit save/title checkpoints are not throttled.
internal sealed class GcoReportSchedule
{
    internal const double IntervalSeconds = 60;
    private double next = IntervalSeconds;
    internal bool HasWorld { get; private set; }

    internal bool PeriodicDue(double elapsedSeconds, bool worldReady)
    {
        if (!worldReady) return false;
        HasWorld = true;
        if (elapsedSeconds < next) return false;
        Attempted(elapsedSeconds);
        return true;
    }

    internal void WorldLoaded(double elapsedSeconds)
    {
        HasWorld = true;
        Attempted(elapsedSeconds);
    }

    internal void Attempted(double elapsedSeconds) => next = elapsedSeconds + IntervalSeconds;

    internal bool WorldEnded()
    {
        bool loaded = HasWorld;
        HasWorld = false;
        return loaded;
    }
}
