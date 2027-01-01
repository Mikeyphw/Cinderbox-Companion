using System.Text;
using System.Text.RegularExpressions;
using System.Runtime.InteropServices;

namespace CinderboxRootProbe;

internal static class ProbeCore
{
    internal const string Version = "1.0.0";
    internal static bool ValidToken(string? token) =>
        token is { Length: 32 } && token.All(c => c is >= '0' and <= '9' or >= 'a' and <= 'f');
    internal static string BasePath(string token)
    {
        if (!ValidToken(token)) throw new ArgumentException("Invalid probe token");
        return "/data/local/tmp/cb-root01-" + token;
    }

    // Read exactly the tiny public challenge, never follow arbitrary operator paths.
    // This internal fixture helper accepts a temp directory only for the host unit tests.
    internal static string ReadMarker(string path, string token, string prefix = "CB_ROOT01")
    {
        try
        {
            using var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite);
            var buffer = new byte[128];
            var n = 0;
            while (n < buffer.Length)
            {
                var read = stream.Read(buffer, n, buffer.Length - n);
                if (read == 0) break;
                n += read;
            }
            var expected = Encoding.ASCII.GetBytes(prefix + ":" + token + "\n");
            return n == expected.Length && buffer.AsSpan(0, n).SequenceEqual(expected) ? "PASS" : "MISMATCH";
        }
        catch (UnauthorizedAccessException) { return "DENIED"; }
        catch (FileNotFoundException) { return "MISSING"; }
        catch (DirectoryNotFoundException) { return "MISSING"; }
        catch (IOException) { return "IO_ERROR"; }
        catch (Exception) { return "UNAVAILABLE"; }
    }

    internal static string CheckLink(string path, string target)
    {
        try
        {
            var actual = new DirectoryInfo(path).LinkTarget;
            return actual == target ? "PASS" : actual == null ? "NOT_LINK_OR_UNAVAILABLE" : "MISMATCH";
        }
        catch (UnauthorizedAccessException) { return "DENIED"; }
        catch (IOException) { return "IO_ERROR"; }
        catch (Exception) { return "UNAVAILABLE"; }
    }

    internal static object InspectFixture(string path, string token) => new
    {
        direct = ReadMarker(Path.Combine(path, "store", "marker"), token),
        relative = ReadMarker(Path.Combine(path, "active", "relative", "marker"), token),
        absolute = ReadMarker(Path.Combine(path, "active", "absolute", "marker"), token),
        relative_link = CheckLink(Path.Combine(path, "active", "relative"), "../store"),
        absolute_link = CheckLink(Path.Combine(path, "active", "absolute"), Path.Combine(path, "store"))
    };

    private static string? ReadProc(string path, int limit)
    {
        try
        {
            using var stream = File.OpenRead(path);
            var bytes = new byte[limit];
            int count = 0;
            while (count < limit)
            {
                int n = stream.Read(bytes, count, limit - count);
                if (n == 0) return Encoding.UTF8.GetString(bytes, 0, count);
                count += n;
            }
            return null; // unexpected size, do not log raw process data
        }
        catch { return null; }
    }
    internal static (int? real, int? effective) ParseUid(string? status)
    {
        var line = status?.Split('\n').SingleOrDefault(x => x.StartsWith("Uid:", StringComparison.Ordinal));
        if (line == null) return (null, null);
        var fields = line.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
        if (fields.Length != 5 || !int.TryParse(fields[1], out var real) || !int.TryParse(fields[2], out var effective))
            return (null, null);
        return (real, effective);
    }
    internal static string? ParseStart(string? stat)
    {
        var end = stat?.LastIndexOf(')') ?? -1;
        if (end < 0 || stat == null || end + 2 >= stat.Length) return null;
        var fields = stat[(end + 2)..].Split(' ', StringSplitOptions.RemoveEmptyEntries);
        return fields.Length > 19 && ulong.TryParse(fields[19], out _) ? fields[19] : null;
    }
    [DllImport("libc", EntryPoint = "readlink", SetLastError = true)]
    private static extern nint ReadLinkNative(string path, [Out] byte[] buffer, nuint size);

    private static string? MountNamespace()
    {
        try
        {
            var ns = new FileInfo("/proc/self/ns/mnt").LinkTarget;
            if (ns != null && Regex.IsMatch(ns, @"^mnt:\[[0-9]+\]$")) return ns;
        }
        catch { }
        try
        {
            var buffer = new byte[128];
            var n = (long)ReadLinkNative("/proc/self/ns/mnt", buffer, (nuint)buffer.Length);
            if (n <= 0 || n >= buffer.Length) return null;
            var ns = Encoding.ASCII.GetString(buffer, 0, (int)n);
            return Regex.IsMatch(ns, @"^mnt:\[[0-9]+\]$") ? ns : null;
        }
        catch { return null; }
    }

    // Optional second candidate: the app's pre-existing private cache filesystem.
    // A random isolated fixture is the only write; no Mods, saves, app config or
    // global filesystem permission changes. Cache placement is NOT a deployment.
    internal static (string status, bool cleaned) Scratch(string cache, string token)
    {
        if (!Directory.Exists(cache)) return ("UNAVAILABLE", true);
        try { if (new DirectoryInfo(cache).LinkTarget != null) return ("UNAVAILABLE", true); }
        catch { return ("UNAVAILABLE", true); }
        var path = Path.Combine(cache, "cb-root01-scratch-" + Guid.NewGuid().ToString("N"));
        if (Directory.Exists(path) || File.Exists(path)) return ("UNAVAILABLE", true);
        bool created = false;
        string status = "UNAVAILABLE";
        bool cleaned = true;
        var store = Path.Combine(path, "store");
        var active = Path.Combine(path, "active");
        var marker = Path.Combine(store, "marker");
        var rel = Path.Combine(active, "relative");
        var abs = Path.Combine(active, "absolute");
        try
        {
            Directory.CreateDirectory(path);
            created = true;
            Directory.CreateDirectory(store);
            Directory.CreateDirectory(active);
            using (var file = new FileStream(marker, FileMode.CreateNew, FileAccess.Write))
                file.Write(Encoding.ASCII.GetBytes("CB_ROOT01:" + token + "\n"));
            Directory.CreateSymbolicLink(rel, "../store");
            Directory.CreateSymbolicLink(abs, store);
            status = ReadMarker(marker, token) == "PASS" &&
                ReadMarker(Path.Combine(rel, "marker"), token) == "PASS" &&
                ReadMarker(Path.Combine(abs, "marker"), token) == "PASS" &&
                CheckLink(rel, "../store") == "PASS" && CheckLink(abs, store) == "PASS" ? "PASS" : "MISMATCH";
        }
        catch (UnauthorizedAccessException) { status = "DENIED"; }
        catch (IOException) { status = "IO_ERROR"; }
        catch { status = "UNAVAILABLE"; }
        finally
        {
            if (created)
            {
                // Delete only known entries, never recursively walk a linked target.
                void RemoveLink(string link)
                {
                    try { if (new DirectoryInfo(link).LinkTarget != null) File.Delete(link); }
                    catch { cleaned = false; }
                }
                RemoveLink(rel); RemoveLink(abs);
                try { if (File.Exists(marker)) File.Delete(marker); } catch { cleaned = false; }
                foreach (var dir in new[] { active, store, path })
                    try { if (Directory.Exists(dir)) Directory.Delete(dir); } catch { cleaned = false; }
                if (Directory.Exists(path)) cleaned = false;
            }
        }
        return (status, cleaned);
    }

    private static object PrivateCache(int? uid, int? euid, string token)
    {
        if (!uid.HasValue || uid.Value < 10000 || uid != euid)
            return new { status = "UNAVAILABLE", cleaned = true };
        int user = uid.Value / 100000;
        var cache = $"/data/user/{user}/com.game.cinderbox/cache";
        // Never create the real cache directory; test only an existing Cinderbox cache.
        var result = Scratch(cache, token);
        return new { status = result.status, cleaned = result.cleaned };
    }

    internal sealed record Identity(int pid, int? uid, int? euid, string? start, string? mount_namespace, string? selinux_context);
    internal static Identity GetIdentity()
    {
        var uid = ParseUid(ReadProc("/proc/self/status", 65536));
        var start = ParseStart(ReadProc("/proc/self/stat", 8192));
        var ns = MountNamespace();
        var context = ReadProc("/proc/self/attr/current", 1024)?.TrimEnd('\0', '\r', '\n');
        if (context == null || !Regex.IsMatch(context, @"^[A-Za-z0-9_:,.-]{1,256}$")) context = null;
        return new Identity(Environment.ProcessId, uid.real, uid.effective, start, ns, context);
    }

    internal static object Run(string token)
    {
        var path = BasePath(token);
        var identity = GetIdentity();
        // Read from this process, not su, run-as, Binder or another process.
        return new
        {
            protocol = 1, version = Version, token, identity.pid, identity.uid, identity.euid, identity.start, identity.mount_namespace, identity.selinux_context,
            findings = InspectFixture(path, token), app_cache_scratch = PrivateCache(identity.uid, identity.euid, token)
        };
    }
}
