using System.Text.Json;
using StardewModdingAPI;
using StardewModdingAPI.Events;

namespace CinderboxPerformance;

public sealed class ModEntry : Mod
{
    private AdapterStatus[] status = [];
    private bool ready;

    public override void Entry(IModHelper helper)
    {
        helper.Events.GameLoop.GameLaunched += OnLaunched;
        helper.ConsoleCommands.Add("cb_perf_status", "Report Cinderbox Performance adapter compatibility; no patches are active.", OnStatus);
        Monitor.Log("Cinderbox Performance initialized in diagnostic mode. No optimization hooks applied.", LogLevel.Info);
    }

    private void OnLaunched(object? sender, GameLaunchedEventArgs e)
    {
        try
        {
            var versions = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
            var hints = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (var mod in Helper.ModRegistry.GetAll())
            {
                var manifest = mod.Manifest;
                versions[manifest.UniqueID] = manifest.Version.ToString();
                // Hints only: a detected package name does not establish hook ownership.
                foreach (string name in new[] { manifest.UniqueID, manifest.Name, manifest.EntryDll ?? "" })
                {
                    string normalized = new(name.Where(char.IsLetterOrDigit).Select(char.ToLowerInvariant).ToArray());
                    if (normalized.Contains("ultrasmooth", StringComparison.Ordinal))
                        hints.Add("ultrasmooth");
                    if (normalized.Contains("purebinarysave", StringComparison.Ordinal))
                        hints.Add("purebinarysave");
                }
            }
            status = Compatibility.Inspect(versions, hints);
            ready = true;
            Monitor.Log($"Compatibility inventory ready ({status.Length} adapters; 0 enabled). Run cb_perf_status.", LogLevel.Info);
        }
        catch (Exception ex)
        {
            ready = false;
            status = [];
            Monitor.Log($"Performance compatibility inventory unavailable: {ex.GetType().Name}. No patches applied.", LogLevel.Warn);
        }
    }

    private void OnStatus(string command, string[] args)
    {
        if (args.Length != 0)
        {
            Monitor.Log("Usage: cb_perf_status", LogLevel.Info);
            return;
        }
        if (!ready)
        {
            Monitor.Log("Performance inventory not ready. No patches are active.", LogLevel.Info);
            return;
        }
        // Single bounded, versioned read-only record usable through FINAL12 console/logs.
        var report = new
        {
            schema = 1,
            mode = "diagnostic",
            activeAdapters = 0,
            adapters = status.Select(x => new { id = x.Id, state = x.State.ToString(), modId = x.ModId, version = x.Version, potentialConflicts = x.PotentialConflicts })
        };
        Monitor.Log("CBPERF_STATUS " + JsonSerializer.Serialize(report), LogLevel.Info);
    }
}
