import com.sdvsync.mods.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

public class UserscriptDownloadCoordinatorTest {
    static void check(boolean ok) {if(!ok) throw new AssertionError();}
    static Map<String,String> headers(String id,String... pairs) {
        Map<String,String> h=new HashMap<>();h.put("x-cb-batch",id);
        for(int i=0;i<pairs.length;i+=2) h.put("x-cb-"+pairs[i],pairs[i+1]);
        return h;
    }
    static UserscriptBatchRegistry.Result call(UserscriptDownloadCoordinator c,String op,String id,String... pairs) {
        return c.handle(op,headers(id,pairs));
    }
    static void status(UserscriptBatchRegistry.Result r,int expected) {
        if(r.status!=expected) throw new AssertionError("expected "+expected+" got "+r.status);
    }
    static String field(UserscriptBatchRegistry.Result r,String k) {status(r,200);return UserscriptProbeTest.field(r.body,k);}
    static final class Adapter implements UserscriptDownloadCoordinator.Admission {
        Map<String,String> states=new HashMap<>();int submits;
        String lastJob,lastIdentity;
        public String submit(String job,String mod,String file,String nxm) {
            check(nxm.contains("/mods/"+mod+"/files/"+file+"?"));
            submits++;lastJob=job;lastIdentity=mod+":"+file;states.put(job,"ACTIVE");return "ACCEPTED";
        }
        public String inspect(String job,String mod,String file) {return states.getOrDefault(job,"BLOCKED");}
        public int activeCount(){return (int)states.values().stream().filter("ACTIVE"::equals).count();}
    }
    static String register(UserscriptBatchRegistry r,List<String> items) {
        String id=UserscriptBatchRegistry.digest(items);
        status(r.handle("POST /usf3/begin",headers(id,"total",String.valueOf(items.size()))),200);
        status(r.handle("POST /usf3/page",headers(id,"offset","0","items",String.join(",",items))),200);
        status(r.handle("POST /usf3/commit",headers(id)),200);
        return id;
    }
    static UserscriptBatchRegistry.Result submit(UserscriptDownloadCoordinator c,String id,int idx,String claim,String pair) {
        String[] ids=pair.split(":");
        return call(c,"POST /usf4/submit",id,"index",String.valueOf(idx),"claim",claim,
            "link-a","nxm://stardewvalley/mods/"+ids[0]+"/files/"+ids[1]+"?key=SYNTHETIC_SECRET&expires=123456789");
    }
    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory("usf4");
        try {
            UserscriptBatchRegistry registry=new UserscriptBatchRegistry(root.resolve("registry").toFile());
            Path runs=root.resolve("runs");
            String id=register(registry,List.of("1:2","3:4","5:6"));
            Adapter a=new Adapter();AtomicLong now=new AtomicLong(100000);
            UserscriptDownloadCoordinator c=new UserscriptDownloadCoordinator(registry,runs.toFile(),a,now::get);
            status(call(c,"POST /usf4/start","a".repeat(64),"slots","1"),409);
            status(call(c,"POST /usf4/start",id,"slots","0"),400);
            status(call(c,"POST /usf4/start",id,"slots","1"),200);
            String claim=field(call(c,"POST /usf4/next",id),"claim");
            check(field(call(c,"POST /usf4/next",id),"state").equals("WAIT"));
            status(submit(c,id,1,claim,"1:2"),409);
            status(submit(c,id,0,claim,"1:2"),200);check(a.submits==1);
            status(submit(c,id,0,claim,"1:2"),409);
            check(field(call(c,"POST /usf4/next",id),"state").equals("WAIT"));
            // Process restart with an already admitted exact job: no duplicate.
            c=new UserscriptDownloadCoordinator(registry,runs.toFile(),a,now::get);
            status(call(c,"POST /usf4/start",id,"slots","1"),200);
            check(field(call(c,"POST /usf4/next",id),"state").equals("WAIT"));check(a.submits==1);
            a.states.put(a.lastJob,"REVIEW");
            claim=field(call(c,"POST /usf4/next",id),"claim");
            status(call(c,"POST /usf4/fail",id,"index","1","claim",claim,"reason","RATE_LIMITED"),200);
            check(field(call(c,"POST /usf4/next",id),"state").equals("WAIT"));
            now.addAndGet(30001);claim=field(call(c,"POST /usf4/next",id),"claim");
            status(submit(c,id,1,claim,"3:4"),200);
            a.states.put(a.lastJob,"RETRY");
            check(field(call(c,"POST /usf4/next",id),"state").equals("WAIT"));
            now.addAndGet(3001);claim=field(call(c,"POST /usf4/next",id),"claim");
            status(submit(c,id,1,claim,"3:4"),200);a.states.put(a.lastJob,"REVIEW");
            claim=field(call(c,"POST /usf4/next",id),"claim");
            status(submit(c,id,2,claim,"5:6"),200);a.states.put(a.lastJob,"COMPLETE");
            check(field(call(c,"POST /usf4/next",id),"state").equals("DONE"));
            check(a.submits==4);
            check(!Files.readString(runs.resolve(id+".run")).contains("SYNTHETIC_SECRET"));
            c=new UserscriptDownloadCoordinator(registry,runs.toFile(),a,now::get);
            status(call(c,"POST /usf4/start",id,"slots","2"),200);
            check(field(call(c,"POST /usf4/next",id),"state").equals("DONE"));
            // Different registered run permits two in-flight jobs but not a third.
            String id2=register(registry,List.of("7:8","9:10","11:12"));
            c=new UserscriptDownloadCoordinator(registry,runs.toFile(),a,now::get);
            status(call(c,"POST /usf4/start",id2,"slots","2"),200);
            claim=field(call(c,"POST /usf4/next",id2),"claim");status(submit(c,id2,0,claim,"7:8"),200);
            claim=field(call(c,"POST /usf4/next",id2),"claim");status(submit(c,id2,1,claim,"9:10"),200);
            check(field(call(c,"POST /usf4/next",id2),"state").equals("WAIT"));
            a.states.put(a.lastJob,"BLOCKED");
            check(field(call(c,"POST /usf4/next",id2),"state").equals("BLOCKED"));
            System.out.println("USF04 durable orchestration: claims, retries, rate limit, restart, slots, duplicate and credential exclusion PASS");
        } finally {
            try(Stream<Path> paths=Files.walk(root)) {
                for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.deleteIfExists(p);
            }
        }
    }
}
