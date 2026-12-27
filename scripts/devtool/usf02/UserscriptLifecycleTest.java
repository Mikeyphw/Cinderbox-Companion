import com.sdvsync.mods.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.stream.Stream;

/** A real loopback lifecycle qualification: no game files or real Nexus credentials. */
public class UserscriptLifecycleTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static String nonce(){return UUID.randomUUID().toString().replace("-","");}
    static String headers(String token,String batch,String extra){
        return UserscriptProbeTest.auth(token,nonce())+"X-CB-Batch: "+batch+"\r\n"+extra;
    }
    static String request(UserscriptProbe p,String method,String path,String token,String batch,String extra,int expected)throws Exception{
        String result=UserscriptProbeTest.http(p.boundPort(),method,path,headers(token,batch,extra));
        UserscriptProbeTest.status(result,expected);return result;
    }
    static String pair(UserscriptProbe p,String code)throws Exception{
        String hello=UserscriptProbeTest.http(p.boundPort(),"GET","/usf2/hello","");
        String challenge=UserscriptProbeTest.field(hello,"challenge");
        String response=UserscriptProbeTest.http(p.boundPort(),"POST","/usf2/pair",
            "X-CB-Code: "+code+"\r\nX-CB-Challenge: "+challenge+"\r\n");
        UserscriptProbeTest.status(response,200);return UserscriptProbeTest.field(response,"token");
    }
    static String revision(String body){
        Matcher m=Pattern.compile("\"revision\":([0-9]+)").matcher(body);check(m.find());return m.group(1);
    }
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("usf08-lifecycle");
        UserscriptProbe p=new UserscriptProbe(0,30000,10000);
        final Set<String> jobs=new HashSet<>();
        UserscriptDownloadCoordinator.Admission adapter=new UserscriptDownloadCoordinator.Admission(){
            public String submit(String job,String mod,String file,String nxm){
                check(nxm.startsWith("nxm://stardewvalley/mods/"+mod+"/files/"+file+"?"));
                check(jobs.add(job));return "ACCEPTED";
            }
            public String inspect(String job,String mod,String file){return jobs.contains(job)?"REVIEW":"BLOCKED";}
            public int activeCount(){return 0;}
        };
        try {
            java.io.File registry=root.resolve("registry").toFile(),runs=root.resolve("runs").toFile();
            String token=pair(p,p.startBatchDownloads(registry,runs,adapter).code);
            String batch=UserscriptBatchRegistry.digest(List.of("1:2","3:4"));
            request(p,"POST","/usf3/begin",token,batch,"X-CB-Total: 2\r\n",200);
            request(p,"POST","/usf3/page",token,batch,"X-CB-Offset: 0\r\nX-CB-Items: 1:2,3:4\r\n",200);
            request(p,"POST","/usf3/commit",token,batch,"",200);
            request(p,"POST","/usf4/start",token,batch,"X-CB-Slots: 1\r\n",200);
            String claim=UserscriptProbeTest.field(request(p,"POST","/usf4/next",token,batch,"",200),"claim");
            String snapshot=request(p,"GET","/usf6/status",token,batch,"X-CB-Offset: 0\r\n",200);
            String rev=revision(snapshot);
            check(p.batchControl(batch,rev,"PAUSE_BATCH",0,0).status==200);
            String link="X-CB-Index: 0\r\nX-CB-Claim: "+claim+"\r\nX-CB-Link-A: nxm://stardewvalley/mods/1/files/2?key=SYNTHETIC&expires=123456789\r\n";
            request(p,"POST","/usf4/submit",token,batch,link,409);check(jobs.isEmpty());
            request(p,"POST","/usf6/control",token,batch,"X-CB-Offset: 0\r\nX-CB-Action: RESUME_BATCH\r\nX-CB-Index: 0\r\nX-CB-Revision: "+rev+"\r\n",409);
            request(p,"POST","/usf2/revoke",token,batch,"",200);
            check(!p.snapshot().listening && p.batchStatus(0).body.contains("\"paused\":true"));
            check(p.batchControl(batch,revision(p.batchStatus(0).body),"RESUME_BATCH",0,0).status==200);
            String fresh=pair(p,p.startBatchDownloads(registry,runs,adapter).code);
            check(!fresh.equals(token));
            request(p,"GET","/usf6/status",token,batch,"X-CB-Offset: 0\r\n",401);
            request(p,"POST","/usf4/start",fresh,batch,"X-CB-Slots: 1\r\n",200);
            String freshClaim=UserscriptProbeTest.field(request(p,"POST","/usf4/next",fresh,batch,"",200),"claim");
            check(!freshClaim.equals(claim));
            request(p,"POST","/usf4/submit",fresh,batch,link,409);
            request(p,"POST","/usf4/submit",fresh,batch,link.replace(claim,freshClaim),200);
            check(jobs.size()==1);
            request(p,"POST","/usf4/submit",fresh,batch,link.replace(claim,freshClaim),409);
            check(jobs.size()==1);
            check(!Files.readString(runs.toPath().resolve(batch+".run")).contains("SYNTHETIC"));
            System.out.println("USF08 authenticated lifecycle: native pause, stale claim/control refusal, revoke, offline resume, re-pair/token rotation, exact-once handoff PASS");
        } finally {
            p.stop();
            try(Stream<Path> paths=Files.walk(root)){
                for(Path path:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(path);
            }
        }
    }
}
