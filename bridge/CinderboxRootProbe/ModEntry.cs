using System.Text.Json;
using StardewModdingAPI;

namespace CinderboxRootProbe;

public sealed class ProbeConfig
{
    public string Token { get; set; } = "";
}

public sealed class ModEntry : Mod
{
    private readonly HashSet<string> used = new(StringComparer.Ordinal);

    public override void Entry(IModHelper helper)
    {
        helper.ConsoleCommands.Add("cb_root01_probe", "Read the explicit CB-ROOT01 fixture: cb_root01_probe <token>", (_, args) =>
        {
            if (args.Length != 1) { Monitor.Log("Provide exactly one prepared root01 token.", LogLevel.Warn); return; }
            Probe(args[0]);
        });
        var config = helper.ReadConfig<ProbeConfig>();
        if (ProbeCore.ValidToken(config.Token))
            helper.Events.GameLoop.GameLaunched += (_, _) => Probe(config.Token);
        else
            Monitor.Log("CB-ROOT01 idle. Set Token in config.json or explicitly run cb_root01_probe.", LogLevel.Info);
    }

    private void Probe(string token)
    {
        if (!ProbeCore.ValidToken(token)) { Monitor.Log("Invalid root01 token.", LogLevel.Warn); return; }
        if (used.Count >= 4 || !used.Add(token)) { Monitor.Log("Probe already used or session limit reached.", LogLevel.Warn); return; }
        try
        {
            Monitor.Log("CB_ROOT01_REPORT " + JsonSerializer.Serialize(ProbeCore.Run(token)), LogLevel.Info);
        }
        catch { Monitor.Log("CB_ROOT01_REPORT_FAILED", LogLevel.Warn); }
    }
}
