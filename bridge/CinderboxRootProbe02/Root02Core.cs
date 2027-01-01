using System.Reflection;
using System.Text;
using System.Text.RegularExpressions;
using CinderboxRootProbe;

namespace CinderboxRootProbe02;

internal static class Root02Core
{
    internal static readonly string[] Links = ["root-relative","root-absolute","uid-relative","uid-absolute"];
    internal static string Fixture(int uid, string token)
    {
        if (uid < 10000 || !ProbeCore.ValidToken(token)) throw new ArgumentException("Invalid UID/token");
        return $"/data/user/{uid / 100000}/com.game.cinderbox/files/cb-root02-{token}";
    }
    internal static string? Normalize(string? value)
    {
        if (string.IsNullOrEmpty(value) || value.Length > 2048 || !Path.IsPathFullyQualified(value) || value.Any(char.IsControl)) return null;
        try
        {
            string p = Path.TrimEndingDirectorySeparator(Path.GetFullPath(value));
            if (p.StartsWith("/data/data/com.game.cinderbox/",StringComparison.Ordinal))
                p = "/data/user/0/com.game.cinderbox/" + p["/data/data/com.game.cinderbox/".Length..];
            return p;
        }
        catch { return null; }
    }
    internal static bool Same(string? left, string? right) => Normalize(left) is { } a && Normalize(right) is { } b && a == b;
    private static string Read(string path, string token)
    {
        try
        {
            using var s = File.OpenRead(path);
            var expected = Encoding.ASCII.GetBytes("CB_ROOT02:" + token + "\n");
            var buffer = new byte[expected.Length + 1]; int n = 0;
            while (n < buffer.Length) { int take = s.Read(buffer,n,buffer.Length-n); if (take == 0) break; n += take; }
            return n == expected.Length && buffer.AsSpan(0,n).SequenceEqual(expected) ? "PASS" : "MISMATCH";
        }
        catch (UnauthorizedAccessException) { return "DENIED"; }
        catch (FileNotFoundException) { return "MISSING"; }
        catch (DirectoryNotFoundException) { return "MISSING"; }
        catch (IOException) { return "IO_ERROR"; }
        catch { return "UNAVAILABLE"; }
    }
    internal static Dictionary<string,string> Inspect(string root, string token)
    {
        var findings = new Dictionary<string,string> { ["direct"] = Read(Path.Combine(root,"store","marker"),token) };
        foreach (string name in Links)
        {
            string p = Path.Combine(root,"active",name);
            string expect = name.EndsWith("relative",StringComparison.Ordinal) ? "../store" : Path.Combine(root,"store");
            findings[name] = Read(Path.Combine(p,"marker"),token);
            findings[name+"-identity"] = ProbeCore.CheckLink(p,expect);
        }
        string mod = Path.Combine(root,"mods","CinderboxRootProbe02");
        findings["mods-link"] = Read(Path.Combine(mod,"marker"),token);
        findings["mods-link-identity"] = ProbeCore.CheckLink(mod,"../store");
        return findings;
    }
    private static string? Property(Assembly assembly, string type, string name)
    {
        try
        {
            var t = assembly.GetType(type,false);
            var p = t?.GetProperty(name,BindingFlags.Public|BindingFlags.NonPublic|BindingFlags.Static);
            return p?.PropertyType == typeof(string) && p.GetMethod?.IsStatic == true && p.DeclaringType?.Assembly == assembly
                ? Normalize(p.GetValue(null) as string) : null;
        }
        catch { return null; }
    }
    internal static object Paths(Assembly smapi, string helperDirectory, string root)
    {
        string? actual = Property(smapi,"StardewModdingAPI.Constants","ModsPath");
        string? android = Property(smapi,"StardewModdingAPI.Mobile.AndroidPaths","Mods");
        string expected = Path.Combine(root,"mods");
        string logical = Path.Combine(expected,"CinderboxRootProbe02");
        string store = Path.Combine(root,"store");
        string? env = null, arg = null; int index = -1;
        try { env = Environment.GetEnvironmentVariable("SMAPI_MODS_PATH"); } catch { }
        try { var args = Environment.GetCommandLineArgs(); index = Array.LastIndexOf(args,"--mods-path");
            if (index >= 0 && index + 1 < args.Length) arg = args[index+1]; } catch { }
        return new { smapi_mvid = smapi.ManifestModule.ModuleVersionId.ToString(),
            smapi_identity = smapi.FullName, actual_mods_path = actual, android_default_mods_path = android,
            probe_directory = Normalize(helperDirectory), actual_matches_fixture = Same(actual,expected),
            probe_from_fixture = Same(helperDirectory,logical) || Same(helperDirectory,store),
            env_override_present = !string.IsNullOrEmpty(env), env_matches_fixture = Same(env,expected),
            arg_override_present = index >= 0, arg_matches_fixture = Same(arg,expected),
            // Only a loaded probe from the staged symlink plus the actual core root
            // constitutes native redirection evidence. Environment or argv alone never do.
            redirect_observed = Same(actual,expected) && (Same(helperDirectory,logical) || Same(helperDirectory,store)) };
    }
    internal static object Run(string token, Assembly smapi, string helperDirectory)
    {
        var uid = ProbeCore.ParseUid(ProbeCore.ReadProc("/proc/self/status",65536));
        if (uid.real == null || uid.real != uid.effective || uid.real < 10000) throw new InvalidOperationException("No app UID");
        string root = Fixture(uid.real.Value,token);
        string? context = ProbeCore.ReadProc("/proc/self/attr/current",1024)?.TrimEnd('\0','\r','\n');
        if (context == null || !Regex.IsMatch(context,@"^[A-Za-z0-9_:,.-]{1,256}$")) context = null;
        return new { protocol = 2, version = "1.0.0", token, pid = Environment.ProcessId, uid = uid.real, euid = uid.effective,
            start = ProbeCore.ParseStart(ProbeCore.ReadProc("/proc/self/stat",8192)),
            mount_namespace = ProbeCore.MountNamespace(), selinux_context = context,
            findings = Inspect(root,token), paths = Paths(smapi,helperDirectory,root) };
    }
}
