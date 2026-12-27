import com.sdvsync.mods.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.*;
import java.util.stream.Stream;

public class UserscriptBatchManagementTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static final class Adapter implements UserscriptDownloadCoordinator.Admission {
        Map<String,String> states=new HashMap<>(), pairs=new HashMap<>();
        String job; int submissions, controls;
        public String submit(String id,String mod,String file,String nxm) {
            check(pairs.put(id,mod+":"+file)==null);job=id;submissions++;states.put(id,"ACTIVE");return "ACCEPTED";
        }
        public String inspect(String id,String mod,String file) {
            return Objects.equals(pairs.get(id),mod+":"+file)?states.get(id):"BLOCKED";
        }
        public int activeCount(){return (int)states.values().stream().filter("ACTIVE"::equals).count();}
        public long[] progress(String job,String mod,String file){return "ACTIVE".equals(inspect(job,mod,file))?new long[]{10,20}:new long[]{0,0};}
        public boolean control(String job,String mod,String file,String action) {
            String state=inspect(job,mod,file);controls++;
            if(action.equals("PAUSE")&&state.equals("ACTIVE"))states.put(job,"PAUSED");
            else if(action.equals("RESUME")&&state.equals("PAUSED"))states.put(job,"ACTIVE");
            else if(action.equals("CANCEL")&&Arrays.asList("ACTIVE","PAUSED").contains(state))states.put(job,"CANCELLED");
            else return false;
            return true;
        }
    }
    static UserscriptBatchRegistry.Result call(UserscriptDownloadCoordinator c,String route,String id,String... headers) {
        return UserscriptDownloadCoordinatorTest.call(c,route,id,headers);
    }
    static void status(UserscriptBatchRegistry.Result r,int code){UserscriptDownloadCoordinatorTest.status(r,code);}
    static String field(UserscriptBatchRegistry.Result r,String key){return UserscriptDownloadCoordinatorTest.field(r,key);}
    static String revision(UserscriptBatchRegistry.Result r){
        status(r,200);Matcher m=Pattern.compile("\"revision\":([0-9]+)").matcher(r.body);check(m.find());return m.group(1);
    }
    static UserscriptBatchRegistry.Result read(UserscriptDownloadCoordinator c,String id){return call(c,"GET /usf6/status",id,"offset","0");}
    static UserscriptBatchRegistry.Result control(UserscriptDownloadCoordinator c,String id,String rev,String action,int index){
        return call(c,"POST /usf6/control",id,"revision",rev,"action",action,"index",String.valueOf(index),"offset","0");
    }
    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory("usf6");
        try {
            UserscriptBatchRegistry registry=new UserscriptBatchRegistry(root.resolve("registry").toFile());
            Path runs=root.resolve("runs");
            String id=UserscriptDownloadCoordinatorTest.register(registry,List.of("1:2","3:4","5:6"));
            String other=UserscriptDownloadCoordinatorTest.register(registry,List.of("9:10"));
            // Exact migration of USF04 run; original manifest remains unchanged.
            UserscriptInstallPolicyStoreTest.runFile(runs,id,"1:2 READY - 0 0","3:4 READY - 0 0","5:6 READY - 0 0");
            Adapter a=new Adapter();AtomicLong clock=new AtomicLong(100000);
            UserscriptDownloadCoordinator c=new UserscriptDownloadCoordinator(registry,runs.toFile(),a,clock::get);
            status(call(c,"POST /usf4/start",id,"slots","1"),200);
            String old=revision(read(c,id));
            String claim=field(call(c,"POST /usf4/next",id),"claim");
            status(control(c,id,old,"PAUSE_BATCH",0),200);
            status(UserscriptDownloadCoordinatorTest.submit(c,id,0,claim,"1:2"),409);check(a.submissions==0);
            check(field(call(c,"POST /usf4/next",id),"state").equals("WAIT"));
            status(control(c,id,old,"RESUME_BATCH",0),409);
            status(control(c,other,revision(read(c,id)),"CANCEL_PENDING",0),409);
            // Restart: scheduling pause and rank saved.
            c=new UserscriptDownloadCoordinator(registry,runs.toFile(),a,clock::get);
            status(call(c,"POST /usf4/start",id,"slots","1"),200);check(read(c,id).body.contains("\"paused\":true"));
            status(control(c,id,revision(read(c,id)),"UP",1),200);
            status(control(c,id,revision(read(c,id)),"RESUME_BATCH",0),200);
            claim=field(call(c,"POST /usf4/next",id),"claim");
            status(UserscriptDownloadCoordinatorTest.submit(c,id,1,claim,"3:4"),200);
            check(a.submissions==1&&a.pairs.get(a.job).equals("3:4"));
            String first=a.job;
            check(read(c,id).body.contains("\"received\":10,\"bytes\":20"));
            // USF05 membership reads the new schema without losing original index.
            UserscriptInstallPolicyStore policies=new UserscriptInstallPolicyStore(registry,runs.toFile(),root.resolve("policies").toFile());
            check(policies.find(first,"3","4").index==1);
            status(control(c,id,revision(read(c,id)),"PAUSE",1),200);
            check(read(c,id).body.contains("\"state\":\"PAUSED\""));
            status(control(c,id,revision(read(c,id)),"RESUME",1),200);
            status(control(c,id,revision(read(c,id)),"CANCEL",1),200);
            check(read(c,id).body.contains("\"state\":\"CANCELLED\""));
            status(control(c,id,revision(read(c,id)),"RETRY",1),200);
            claim=field(call(c,"POST /usf4/next",id),"claim");
            status(UserscriptDownloadCoordinatorTest.submit(c,id,1,claim,"3:4"),200);
            check(!first.equals(a.job)&&a.submissions==2);
            a.states.put(a.job,"BLOCKED");
            status(control(c,id,revision(read(c,id)),"RETRY",1),409);
            a.states.put(a.job,"REVIEW");
            status(control(c,id,revision(read(c,id)),"CANCEL",1),409);
            a.states.put(a.job,"COMPLETE");
            status(control(c,id,revision(read(c,id)),"CANCEL_PENDING",0),200);
            check(field(call(c,"POST /usf4/next",id),"state").equals("DONE"));
            check(read(c,id).body.contains("\"state\":\"COMPLETE\""));
            check(a.controls==3&&a.submissions==2);
            check(!Files.readString(runs.resolve(id+".run")).contains("SYNTHETIC_SECRET"));
            check(registry.registeredItems(id).equals(List.of("1:2","3:4","5:6")));
            status(call(c,"GET /usf6/status",id,"offset","3"),400);
            // Fresh process can open an existing run without starting a listener or handing off a link.
            UserscriptProbe local=new UserscriptProbe(0,30000,10000);
            check(local.savedRuns(root.resolve("registry").toFile(),runs.toFile()).equals(List.of(id)));
            status(local.openSavedBatch(root.resolve("registry").toFile(),runs.toFile(),a,other),409);
            status(local.openSavedBatch(root.resolve("registry").toFile(),runs.toFile(),a,id),200);
            check(!local.snapshot().listening && a.submissions==2);
            status(local.batchControl(id,revision(local.batchStatus(0)),"PAUSE_BATCH",0,0),200);
            local=new UserscriptProbe(0,30000,10000);
            status(local.openSavedBatch(root.resolve("registry").toFile(),runs.toFile(),a,id),200);
            check(local.batchStatus(0).body.contains("\"paused\":true"));
            local.startBatchDownloads(root.resolve("registry").toFile(),runs.toFile(),a);
            try { status(local.openSavedBatch(root.resolve("registry").toFile(),runs.toFile(),a,id),409); }
            finally { local.stop(); }
            System.out.println("USF06 migration, durable pause/rank, stale controls, claim invalidation, native progress/actions, explicit safe retry, review completion, batch isolation PASS");
        } finally {
            try(Stream<Path> paths=Files.walk(root)) {
                for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(p);
            }
        }
    }
}
