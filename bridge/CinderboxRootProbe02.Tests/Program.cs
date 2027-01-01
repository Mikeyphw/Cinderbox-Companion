using CinderboxRootProbe02;
using System.Text.Json;
static void Check(bool b,string msg) { if (!b) throw new Exception(msg); }
string token = new('a',32);
Check(Root02Core.Fixture(1012345,token).StartsWith("/data/user/10/"),"multi-user path");
Check(Root02Core.Same("/data/data/com.game.cinderbox/files/a","/data/user/0/com.game.cinderbox/files/a"),"system alias");
Check(!Root02Core.Same("/data/data/other/files/a","/data/user/0/other/files/a"),"unrelated alias");
string root = Directory.CreateTempSubdirectory("cb-root02-test-").FullName;
try
{
    Directory.CreateDirectory(Path.Combine(root,"store"));
    Directory.CreateDirectory(Path.Combine(root,"active"));
    Directory.CreateDirectory(Path.Combine(root,"mods"));
    File.WriteAllText(Path.Combine(root,"store","marker"),"CB_ROOT02:"+token+"\n");
    foreach (string n in Root02Core.Links) Directory.CreateSymbolicLink(Path.Combine(root,"active",n),n.EndsWith("relative") ? "../store" : Path.Combine(root,"store"));
    Directory.CreateSymbolicLink(Path.Combine(root,"mods","CinderboxRootProbe02"),"../store");
    Check(Root02Core.Inspect(root,token).Values.All(v=>v=="PASS"),"four link paths and isolated mods link");
    Check(Root02Core.Inspect(root,new string('b',32))["direct"]=="MISMATCH","token mismatch");
    File.Delete(Path.Combine(root,"active","root-relative"));
    Directory.CreateSymbolicLink(Path.Combine(root,"active","root-relative"),Path.Combine(root,"store"));
    Check(Root02Core.Inspect(root,token)["root-relative-identity"]=="MISMATCH","link target distinction");
    var p=JsonSerializer.SerializeToElement(Root02Core.Paths(typeof(Program).Assembly,Path.Combine(root,"store"),root));
    Check(!p.GetProperty("redirect_observed").GetBoolean(),"helper location alone is insufficient");
}
finally { Directory.Delete(root,true); }
Console.WriteLine("CB_ROOT02_MANAGED_FIXTURES_PASS");
