namespace CinderboxConsoleBridge;

// Only the exact local slash-command namespace belongs to this mod.
internal static class ChatCommandCore
{
    internal static bool TryExtract(string? input, out string command)
    {
        command = "";
        if (input == null) return false;
        var text = input.TrimStart();
        if (text.StartsWith('/')) text = text[1..];
        if (!text.StartsWith("smapi", StringComparison.OrdinalIgnoreCase)
            || (text.Length > 5 && !char.IsWhiteSpace(text[5]))) return false;
        command = text[5..].Trim();
        return true;
    }

    internal static bool Valid(string command) =>
        command.Length is > 0 and <= 1024 && !command.Any(char.IsControl);

    internal static string Line(string text, int limit = 160) =>
        new(text.Take(limit).Select(c => char.IsControl(c) ? ' ' : c).ToArray());

    internal static string Name(string command) =>
        Line(command.Split(' ', StringSplitOptions.RemoveEmptyEntries).FirstOrDefault() ?? "", 80);

    internal static string[] Suggest(IEnumerable<string> names, string prefix) =>
        names.Where(n => n.StartsWith(prefix, StringComparison.OrdinalIgnoreCase))
            .Distinct(StringComparer.OrdinalIgnoreCase).OrderBy(n => n, StringComparer.OrdinalIgnoreCase)
            .Take(12).Select(n => Line(n, 60)).ToArray();
}
