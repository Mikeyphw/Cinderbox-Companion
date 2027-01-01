using CinderboxRootProbe;
using System.Runtime.InteropServices;
using System.Text;

namespace CinderboxPrivateProbe;

internal static class PrivateCore
{
    [DllImport("libc", EntryPoint = "mkdir", SetLastError = true)]
    private static extern int Mkdir(string path, uint mode);
    internal static bool ValidPhase(string phase) => phase is "create" or "verify";
    private static bool PlainDir(string path) => Directory.Exists(path) && new DirectoryInfo(path).LinkTarget == null;
    internal static string Marker(string token) => "CB_ROOT02:" + token + "\n";
    private static string Read(string path, string token) => ProbeCore.ReadMarker(path, token, "CB_ROOT02");

    internal static Dictionary<string, string> Inspect(string path, string token, bool root)
    {
        var store = Path.Combine(path, "store");
        var links = Path.Combine(path, root ? "root" : "active");
        return new()
        {
            ["direct"] = Read(Path.Combine(store, "marker"), token),
            ["relative"] = Read(Path.Combine(links, "relative", "marker"), token),
            ["absolute"] = Read(Path.Combine(links, "absolute", "marker"), token),
            ["relative_link"] = ProbeCore.CheckLink(Path.Combine(links, "relative"), "../store"),
            ["absolute_link"] = ProbeCore.CheckLink(Path.Combine(links, "absolute"), store),
            ["root_marker"] = root ? Read(Path.Combine(links, "marker"), token) : "NOT_TESTED"
        };
    }

    internal static object Exercise(string files, string token, string phase)
    {
        if (!ProbeCore.ValidToken(token) || !ValidPhase(phase)) throw new ArgumentException("Invalid challenge");
        var path = Path.Combine(files, "cb-root02-" + token);
        string status = "UNAVAILABLE";
        Dictionary<string, string>? app = null, root = null;
        try
        {
            if (!PlainDir(files)) return new { status = "FILES_UNAVAILABLE", app, root };
            if (phase == "create")
            {
                // Exclusive creation. A failed or interrupted run is never reused.
                if (Mkdir(path, 448) != 0) return new { status = "CREATE_REFUSED", app, root };
                var store = Directory.CreateDirectory(Path.Combine(path, "store")).FullName;
                var active = Directory.CreateDirectory(Path.Combine(path, "active")).FullName;
                Directory.CreateDirectory(Path.Combine(path, "root"));
                using (var stream = new FileStream(Path.Combine(store, "marker"), FileMode.CreateNew, FileAccess.Write))
                    stream.Write(Encoding.ASCII.GetBytes(Marker(token)));
                Directory.CreateSymbolicLink(Path.Combine(active, "relative"), "../store");
                Directory.CreateSymbolicLink(Path.Combine(active, "absolute"), store);
            }
            if (!PlainDir(path) || !PlainDir(Path.Combine(path, "store")) ||
                !PlainDir(Path.Combine(path, "active")) || !PlainDir(Path.Combine(path, "root")))
                return new { status = "FIXTURE_INVALID", app, root };
            app = Inspect(path, token, false);
            if (phase == "verify") root = Inspect(path, token, true);
            status = "MEASURED";
        }
        catch (UnauthorizedAccessException) { status = "DENIED"; }
        catch (IOException) { status = "IO_ERROR"; }
        catch (Exception) { status = "UNAVAILABLE"; }
        // Root cleans only named scratch objects after collecting evidence.
        return new { status, app, root };
    }

    internal static object Run(string token, string phase)
    {
        var identity = ProbeCore.GetIdentity();
        if (identity.uid is not int uid || uid < 10000 || identity.euid != uid)
            throw new InvalidOperationException("App identity unavailable");
        var candidate = $"/data/user/{uid / 100000}/com.game.cinderbox/files";
        return new { protocol = 2, version = "1.0.0", token, phase, identity,
            result = Exercise(candidate, token, phase) };
    }
}
