using CinderboxPerformance;
using Newtonsoft.Json.Linq;
using System.Text.Json;

internal static class ScoCorpusQualification
{
    // Offline source-only qualification of the user's extracted JSON corpus.
    // Does not execute CP, inspect game assets, or rewrite the corpus.
    internal static int Run(string root)
    {
        int packs = 0, documents = 0, admitted = 0, skipped = 0, rejected = 0, patches = 0, includes = 0;
        var paths = Directory.EnumerateFiles(root, "*", SearchOption.AllDirectories)
            .Where(p => Path.GetFileName(p).Equals("manifest.json", StringComparison.OrdinalIgnoreCase));
        foreach (string manifest in paths)
        {
            try
            {
                if (!CpTokenCache.TryParse(File.ReadAllText(manifest), out var data) ||
                    !string.Equals((string?)data?["ContentPackFor"]?["UniqueID"], "Pathoschild.ContentPatcher", StringComparison.OrdinalIgnoreCase))
                    continue;
                packs++;
                string directory = Path.GetDirectoryName(manifest)!;
                foreach (string file in Directory.EnumerateFiles(directory, "*", SearchOption.AllDirectories))
                {
                    if (!Path.GetExtension(file).Equals(".json", StringComparison.OrdinalIgnoreCase)) continue;
                    bool main = Path.GetDirectoryName(file) == directory &&
                        Path.GetFileName(file).Equals("content.json", StringComparison.OrdinalIgnoreCase);
                    if (new FileInfo(file).Length > ScoCompiler.MaxChars) { skipped++; continue; }
                    string source = File.ReadAllText(file);
                    // Nonroot JSON with a Changes-only envelope is a candidate
                    // Include document, not proof it is reachable.
                    if (!main && (!CpTokenCache.TryParse(source, out var token) || token is not JObject obj ||
                        obj.Properties().Any(p => p.Name != "Changes") || obj["Changes"] is not JArray))
                    { skipped++; continue; }
                    documents++;
                    var plan = ScoCompiler.Compile(source, main);
                    if (plan == null) { rejected++; continue; }
                    admitted++; patches += plan.Patches; includes += plan.Includes;
                }
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or Newtonsoft.Json.JsonException or ArgumentException)
            { rejected++; }
        }
        Console.WriteLine(JsonSerializer.Serialize(new { schema = 1, packs, documents, admitted, skipped, rejected, patches, includes,
            evidence = "offline source-only; not native CP or gameplay qualification" }));
        return 0;
    }
}
