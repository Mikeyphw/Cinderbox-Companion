using System.Text.Json;
using StardewModdingAPI;
using CinderboxRootProbe;

namespace CinderboxPrivateProbe;

public sealed class ProbeConfig
{
    public string Token { get; set; } = "";
    public string Phase { get; set; } = "";
}

public sealed class ModEntry : Mod
{
    public override void Entry(IModHelper helper)
    {
        var config = helper.ReadConfig<ProbeConfig>();
        if (ProbeCore.ValidToken(config.Token) && PrivateCore.ValidPhase(config.Phase))
        {
            helper.Events.GameLoop.GameLaunched += (_, _) =>
            {
                try { Monitor.Log("CB_ROOT02_REPORT " + JsonSerializer.Serialize(PrivateCore.Run(config.Token, config.Phase)), LogLevel.Info); }
                catch { Monitor.Log("CB_ROOT02_REPORT_FAILED", LogLevel.Warn); }
            };
        }
        else Monitor.Log("CB-ROOT02 idle. Configure a fresh Token and Phase (create or verify).", LogLevel.Info);
    }
}
