using System.Reflection;
using System.Text;

namespace CinderboxConsoleBridge;

// In-memory only; no command arguments are written by this model to disk.
internal sealed class NativeConsoleModel
{
    private readonly List<string> history = [];
    private readonly List<string> activity = [];
    private int historyIndex;
    private string historyDraft = "";
    private string input = "";
    internal string Input
    {
        get => input;
        set { input = value; historyIndex = history.Count; historyDraft = value; }
    }
    internal IReadOnlyList<string> Activity => activity;
    internal void Add(string line)
    {
        activity.Add(ChatCommandCore.Line(line, 512));
        if (activity.Count > 200) activity.RemoveAt(0);
    }
    internal bool ReplaceDraft(string text)
    {
        if (text.Length > 1024 || text.Any(char.IsControl)) return false;
        Input = text; historyIndex = history.Count; historyDraft = text; return true;
    }
    internal void Append(string text)
    {
        if (Input.Length + text.Length <= 1024 && !text.Any(char.IsControl)) Input += text;
    }
    internal void Backspace() { if (Input.Length > 0) Input = Input[..^1]; }
    internal void Record(string command)
    {
        if (history.Count == 0 || history[^1] != command) history.Add(command);
        if (history.Count > 50) history.RemoveAt(0);
        historyIndex = history.Count; historyDraft = "";
    }
    internal void Recall(int step)
    {
        if (historyIndex == history.Count) historyDraft = Input;
        historyIndex = Math.Clamp(historyIndex + step, 0, history.Count);
        input = historyIndex == history.Count ? historyDraft : history[historyIndex];
    }
    internal string[] Suggestions(IEnumerable<string> catalog)
    {
        string prefix = Input.TrimStart();
        if (prefix.Contains(' ')) return [];
        return ChatCommandCore.Suggest(catalog, prefix).Take(4).ToArray();
    }
}

// Bind to the current process's actual SMAPI log, never a guessed shared path.
internal static class NativeConsoleLog
{
    private const BindingFlags All = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Instance | BindingFlags.Static;
    internal static string? Resolve(Assembly assembly)
    {
        try
        {
            var core = assembly.GetType("StardewModdingAPI.Framework.SCore");
            var instance = core?.GetProperty("Instance", All)?.GetValue(null);
            var manager = core?.GetField("LogManager", All)?.GetValue(instance);
            var file = manager?.GetType().GetField("LogFile", All)?.GetValue(manager);
            var path = file?.GetType().GetProperty("Path", All)?.GetValue(file) as string;
            return path != null && Path.IsPathFullyQualified(path) ? path : null;
        }
        catch { return null; }
    }

    internal sealed record Snapshot(string[] Lines, string Status);
    internal static Snapshot Read(string? path)
    {
        if (path == null) return new([], "Live log path unavailable on this SMAPI build.");
        try
        {
            using var file = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            long start = Math.Max(0, file.Length - 64 * 1024);
            file.Seek(start, SeekOrigin.Begin);
            byte[] bytes = new byte[64 * 1024];
            int count = 0, n;
            while (count < bytes.Length && (n = file.Read(bytes, count, bytes.Length - count)) > 0) count += n;
            var lines = Encoding.UTF8.GetString(bytes, 0, count).Split('\n');
            // Discard partial first line and incomplete last write.
            int end = Math.Max(0, lines.Length - 1);
            return new(lines.Skip(start > 0 ? 1 : 0).Take(Math.Max(0, end - (start > 0 ? 1 : 0)))
                .TakeLast(200).Select(l => ChatCommandCore.Line(l.TrimEnd('\r'), 512)).ToArray(), "Live log · latest 200 lines");
        }
        catch { return new([], "Live log temporarily unavailable."); }
    }
}
