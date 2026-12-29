using CinderboxPerformance;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using System.Text;
using System.Security.Cryptography;

static void Check(bool ok, string reason) { if (!ok) throw new Exception(reason); }
string dir = Path.Combine(Path.GetTempPath(), "cb-cp-test-" + Guid.NewGuid().ToString("N"));
try
{
    var cache = new CpTokenCache(dir);
    string json = """{ "Format":"2.9.1", /* retained by original parser */ "Changes":[{"Action":"Include","FromFile":"maps/a.json"},{"Action":"EditData","Entries":{"a":123,"b":1.25,"c":false,"d":null,"e":"é漢字"}}], }""";
    string key = CpTokenCache.Key("v1", json);
    Check(key != CpTokenCache.Key("v1", json + " "), "source change must invalidate");
    Check(key != CpTokenCache.Key("v2", json), "runtime/schema change must invalidate");
    Check(CpTokenCache.TryParse(json, out JToken? token), "parse JSONC");
    Check(cache.TryWrite(key, token!), "write token cache");
    Check(cache.TryRead(key, out JToken? read), "cold reopen");
    Check(JToken.DeepEquals(token, read), "token roundtrip");
    Check(new CpTokenCache(dir).TryRead(key, out JToken? replay), "persistent reopen");
    ((JObject)read!)["Format"] = "changed";
    Check((string?)replay!["Format"] == "2.9.1", "fresh graph on each read");
    Check(!cache.TryRead(CpTokenCache.Key("v1", json + " "), out _), "different source is uncached");
    Check(!CpTokenCache.TryParse("""{"x":1,"x":2}""", out _), "duplicate property must bypass");
    Check(!CpTokenCache.TryParse("""{"x":1} {"y":2}""", out _), "trailing second object must bypass");
    Check(!CpTokenCache.TryParse("""{"x":""", out _), "invalid parser input must bypass");
    Check(!cache.TryWrite(CpTokenCache.Key("v1", "date"), new JObject { ["x"] = DateTime.UtcNow }), "unsupported tokens must bypass");
    string path = Path.Combine(dir, key + ".cpt");
    byte[] corrupted = File.ReadAllBytes(path);
    corrupted[^1] ^= 1;
    File.WriteAllBytes(path, corrupted);
    Check(!cache.TryRead(key, out _), "corrupt payload must bypass");
    Check(cache.TryWrite(key, token!), "replace corrupt entry");
    // A structurally invalid payload with a valid digest must also fail open.
    using (var file = File.Create(path))
    using (var writer = new BinaryWriter(file, Encoding.UTF8))
    {
        byte[] payload = [255];
        writer.Write(1);
        writer.Write(Convert.FromHexString(key));
        writer.Write(SHA256.HashData(payload));
        writer.Write(payload.Length);
        writer.Write(payload);
    }
    Check(!cache.TryRead(key, out _), "unknown token with valid checksum must bypass");
    Check(cache.TryWrite(key, token!), "replace structurally invalid entry");
    File.WriteAllBytes(path, File.ReadAllBytes(path)[..32]);
    Check(!cache.TryRead(key, out _), "truncated entry must bypass");
    // Behavioral parity on supported ordinary typed models, not a substitute for CP-device tests.
    var settings = new JsonSerializerSettings { ObjectCreationHandling = ObjectCreationHandling.Replace };
    var serializer = JsonSerializer.CreateDefault(settings);
    using var reader = token!.CreateReader();
    var replayModel = serializer.Deserialize<SampleConfig>(reader);
    var original = JsonConvert.DeserializeObject<SampleConfig>(json, settings);
    Check(JsonConvert.SerializeObject(original) == JsonConvert.SerializeObject(replayModel), "typed replay equivalence");
    Console.WriteLine("CP01–CP02 token cache contracts passed.");
}
finally { if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true); }

public sealed class SampleConfig
{
    public string? Format { get; set; }
    public List<Dictionary<string, object?>> Changes { get; set; } = [];
}
