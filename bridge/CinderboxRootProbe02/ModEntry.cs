using System.Text.Json;
using CinderboxRootProbe;
using StardewModdingAPI;

namespace CinderboxRootProbe02;

public sealed class ProbeConfig { public string Token { get; set; } = ""; }
public sealed class ModEntry : Mod
{
    private readonly HashSet<string> used = new(StringComparer.Ordinal);
    public override void Entry(IModHelper helper)
    {
        helper.ConsoleCommands.Add("cb_root02_probe","Inspect a prepared private storage fixture: cb_root02_probe <token>",(_,args) =>
        { if (args.Length == 1) Run(args[0]); else Monitor.Log("Supply a prepared 32-character token.",LogLevel.Warn); });
        var config = helper.ReadConfig<ProbeConfig>();
        if (ProbeCore.ValidToken(config.Token)) helper.Events.GameLoop.GameLaunched += (_,_) => Run(config.Token);
        else Monitor.Log("CB-ROOT02 idle; run cb_root02_probe <token> after title loads.",LogLevel.Info);
    }
    private void Run(string token)
    {
        if (!ProbeCore.ValidToken(token) || used.Count >= 4 || !used.Add(token))
        { Monitor.Log("Invalid/repeated storage qualification token.",LogLevel.Warn); return; }
        try { Monitor.Log("CB_ROOT02_REPORT " + JsonSerializer.Serialize(Root02Core.Run(token,typeof(IModHelper).Assembly,Helper.DirectoryPath)),LogLevel.Info); }
        catch (Exception ex) { Monitor.Log("CB_ROOT02_REPORT_FAILED " + ex.GetType().Name,LogLevel.Warn); }
    }
}
