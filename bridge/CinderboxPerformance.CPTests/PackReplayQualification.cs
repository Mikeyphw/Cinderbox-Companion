using CinderboxPerformance;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;

internal static class PackReplayQualification
{
    // Optional local-only test. Sources are operator-supplied extracted pack directories.
    // CI never requires or redistributes the packs; report counts rather than source data.
    internal static void Run(string temporary)
    {
        string? value = Environment.GetEnvironmentVariable("CP07_PACK_ROOTS");
        if (string.IsNullOrWhiteSpace(value)) return;
        var cache = new CpTokenCache(Path.Combine(temporary, "cp07-local-pack"));
        int checkedDocs = 0, bypassed = 0, parserErrors = 0;
        foreach (var supplied in value.Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries))
        {
            if (!Directory.Exists(supplied)) throw new DirectoryNotFoundException("CP07 pack root not found");
            foreach (var manifestPath in Directory.EnumerateFiles(supplied, "manifest.json", SearchOption.AllDirectories))
            {
                JObject manifest;
                try { manifest = JObject.Parse(File.ReadAllText(manifestPath)); }
                catch (JsonException) { parserErrors++; continue; }
                if (!string.Equals((string?)manifest["ContentPackFor"]?["UniqueID"], "Pathoschild.ContentPatcher", StringComparison.OrdinalIgnoreCase)) continue;
                foreach (var path in Directory.EnumerateFiles(Path.GetDirectoryName(manifestPath)!, "*.json", SearchOption.AllDirectories))
                {
                    if (new FileInfo(path).Length > 16*1024*1024) { bypassed++; continue; }
                    string source = File.ReadAllText(path);
                    JObject original;
                    try { original = JObject.Parse(source); }
                    catch (JsonException) { parserErrors++; continue; }
                    if (original["Changes"] is not JArray) continue;
                    if (!CpTokenCache.TryParse(source, out var token)) { bypassed++; continue; }
                    if (!JToken.DeepEquals(original, token)) throw new InvalidOperationException("CP07 pack token parse parity mismatch");
                    string key = CpTokenCache.Key("cp07-private-local", source);
                    if (!cache.TryWrite(key, token!)) { bypassed++; continue; }
                    if (!cache.TryRead(key, out var replay) || !JToken.DeepEquals(original, replay))
                        throw new InvalidOperationException("CP07 pack token persistence mismatch");
                    checkedDocs++;
                }
            }
        }
        if (checkedDocs == 0) throw new InvalidOperationException("CP07 selected pack roots produced no eligible change documents");
        Console.WriteLine($"CP07 private local JSON token parity: {checkedDocs} documents; {bypassed} bypassed; {parserErrors} parse refusals.");
    }
}
