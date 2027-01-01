using CinderboxPerformance;
using Newtonsoft.Json;
using Newtonsoft.Json.Linq;
using System.Text;
using System.Security.Cryptography;

if (args.Length == 2 && args[0] == "--sco-corpus")
{
    Environment.ExitCode = ScoCorpusQualification.Run(args[1]);
    return;
}

GcoTests.Run();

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
    var hot = new CpHotCache(budget: 32 * 1024, limit: 2);
    Check(!hot.TryPromote(key, token!), "disabled hot tier must not retain tokens");
    hot.SetEnabled(true);
    Check(cache.TryWrite(key, token!), "seed persistent include");
    Check(cache.TryRead(key, out JToken? disk), "verified disk include");
    Check(hot.TryPromote(key, disk!), "promote verified include");
    ((JObject)disk!)["Format"] = "changed by caller";
    Check(hot.TryGet(key, out JToken? first), "first warm include hit");
    Check(JToken.DeepEquals(token, first), "promotion takes private snapshot");
    ((JObject)first!)["Format"] = "mutated by converter";
    Check(hot.TryGet(key, out JToken? second), "second warm include hit");
    Check(JToken.DeepEquals(token, second), "hot read must be isolated");
    using (var hotReader = second!.CreateReader())
        Check(JsonConvert.SerializeObject(serializer.Deserialize<SampleConfig>(hotReader)) == JsonConvert.SerializeObject(original),
            "hot typed model equivalence");
    string changedKey = CpTokenCache.Key("v1", json + " ");
    Check(!hot.TryGet(changedKey, out _), "edited include must miss");
    Check(!hot.TryGet(CpTokenCache.Key("v2", json), out _), "changed runtime identity must miss");
    Check(hot.TryPromote(changedKey, new JObject { ["x"] = "changed" }), "second entry");
    Check(hot.TryGet(key, out _), "refresh LRU");
    Check(hot.TryPromote("third", new JObject { ["x"] = "third" }), "third entry evicts LRU");
    Check(!hot.TryGet(changedKey, out _), "LRU evicts older include");
    Check(hot.TryGet(key, out _), "LRU retains recently used include");
    Check(hot.Snapshot().Count == 2 && hot.Snapshot().Evictions == 1, "count budget");
    Check(!hot.TryPromote("oversize", new JObject { ["x"] = new string('x', 32 * 1024) }), "byte budget");
    Check(!hot.TryPromote("unsupported", new JObject { ["x"] = DateTime.UtcNow }), "unsupported scalar cannot promote");
    Check(hot.Snapshot().Count == 2 && hot.Snapshot().EstimatedBytes <= 32 * 1024, "rejected entries do not evict");
    hot.Forget(key);
    Check(!hot.TryGet(key, out _), "failed replay can invalidate hot tier");
    hot.SetEnabled(false);
    Check(hot.Snapshot().Count == 0 && hot.Snapshot().EstimatedBytes == 0 && !hot.Snapshot().Enabled,
        "disable releases memory");
    hot.SetEnabled(true);
    Check(!hot.TryGet("third", out _), "reenable starts empty");
    var byteLimited = new CpHotCache(budget: 2000, limit: 64);
    byteLimited.SetEnabled(true);
    Check(byteLimited.TryPromote("one", new JObject { ["x"] = "a" }), "byte-limited cache admits small tree");
    Check(byteLimited.TryPromote("two", new JObject { ["x"] = "b" }), "byte-limited cache can evict");
    Check(byteLimited.Snapshot().Count == 1 && !byteLimited.TryGet("one", out _), "byte pressure evicts independently of count");
    Console.WriteLine("CP02 session include cache contracts passed.");
    EvaluationTests.Run();
    Alpha11Tests.Run();
    Alpha12Tests.Run();
    Alpha18Tests.Run();
    NativeOwnershipTests.Run();
    AssetCacheTests.Run(dir);
    VisualTests.Run();
    MenuTests.Run();
    ScoTests.Run(dir);
    Cp08Cp09Tests.Run();
    Cp10Tests.Run();
    Cp10HotfixTests.Run(dir);
    Cp11Tests.Run();
    Cp12Tests.Run();
    QualificationTests.Run(dir);
    PackReplayQualification.Run(dir);
}
finally { if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true); }

public sealed class SampleConfig
{
    public string? Format { get; set; }
    public List<Dictionary<string, object?>> Changes { get; set; } = [];
}

