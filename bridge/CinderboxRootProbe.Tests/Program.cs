using CinderboxRootProbe;

static void Check(bool condition, string name)
{
    if (!condition) throw new Exception("Failed: " + name);
}
var token = new string('a', 32);
Check(ProbeCore.ValidToken(token), "valid lowercase token");
Check(!ProbeCore.ValidToken("../" + token) && !ProbeCore.ValidToken(new string('A', 32)), "invalid path tokens");
Check(ProbeCore.ParseUid("Name:\ttest\nUid:\t12345\t12345\t12345\t12345\n") == (12345, 12345), "uid parse");
var stat = "123 (game (a)b) " + string.Join(" ", Enumerable.Range(3, 25));
Check(ProbeCore.ParseStart(stat) == "22", "stat start time with parens");
var root = Directory.CreateTempSubdirectory("cb-root01-test-").FullName;
try
{
    var scratch = ProbeCore.Scratch(root, token);
    Check(scratch.status == "PASS" && scratch.cleaned, "app-owned disposable cache fixture");
    Check(!Directory.EnumerateFileSystemEntries(root).Any(), "scratch left no files");
    var store = Directory.CreateDirectory(Path.Combine(root, "store")).FullName;
    var active = Directory.CreateDirectory(Path.Combine(root, "active")).FullName;
    File.WriteAllText(Path.Combine(store, "marker"), "CB_ROOT01:" + token + "\n");
    var rel = Path.Combine(active, "relative");
    var abs = Path.Combine(active, "absolute");
    Directory.CreateSymbolicLink(rel, "../store");
    Directory.CreateSymbolicLink(abs, store);
    Check(ProbeCore.ReadMarker(Path.Combine(rel, "marker"), token) == "PASS", "relative link read");
    Check(ProbeCore.ReadMarker(Path.Combine(abs, "marker"), token) == "PASS", "absolute link read");
    Check(ProbeCore.CheckLink(rel, "../store") == "PASS", "relative link identity");
    Check(ProbeCore.CheckLink(abs, store) == "PASS", "absolute link identity");
    Check(ProbeCore.ReadMarker(Path.Combine(rel, "marker"), new string('b',32)) == "MISMATCH", "wrong challenge");
    Check(ProbeCore.ReadMarker(Path.Combine(active, "absent"), token) == "MISSING", "missing marker");
    File.WriteAllText(Path.Combine(store, "marker"), new string('x', 4096));
    Check(ProbeCore.ReadMarker(Path.Combine(store, "marker"), token) == "MISMATCH", "bounded marker read");
}
finally { Directory.Delete(root, true); }
Console.WriteLine("CB_ROOT01_MANAGED_FIXTURE_PASS");
