using System.Text.Json;
using CinderboxPrivateProbe;
var files = Directory.CreateTempSubdirectory("cb-root02-host-").FullName;
var token = new string('a', 32);
void Check(bool condition, string name) { if (!condition) throw new Exception(name); }
JsonElement Run(string phase) => JsonSerializer.SerializeToElement(PrivateCore.Exercise(files, token, phase));
try
{
    var create = Run("create");
    Check(create.GetProperty("status").GetString() == "MEASURED", "create");
    Check(create.GetProperty("app").GetProperty("absolute").GetString() == "PASS", "app link");
    Check(Run("create").GetProperty("status").GetString() == "CREATE_REFUSED", "exclusive create");
    var path = Path.Combine(files, "cb-root02-" + token);
    var links = Path.Combine(path, "root");
    Directory.CreateSymbolicLink(Path.Combine(links, "relative"), "../store");
    Directory.CreateSymbolicLink(Path.Combine(links, "absolute"), Path.Combine(path, "store"));
    File.WriteAllText(Path.Combine(links, "marker"), PrivateCore.Marker(token));
    var verify = Run("verify");
    Check(verify.GetProperty("root").EnumerateObject().All(p => p.Value.GetString() == "PASS"), "root fixture");
    File.Delete(Path.Combine(links, "marker"));
    Check(Run("verify").GetProperty("root").GetProperty("root_marker").GetString() == "MISSING", "negative marker");
}
finally { Directory.Delete(files, true); }
Console.WriteLine("CB_ROOT02_MANAGED_FIXTURE_PASS");
