import com.sdvsync.mods.*;
import com.sdvsync.mods.UserscriptDownloadCoordinator.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

public class UserscriptOutcomeRecoveryTest {
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    static String job(){return UUID.randomUUID().toString();}
    static void status(UserscriptBatchRegistry.Result r,int expected){UserscriptDownloadCoordinatorTest.status(r,expected);}
    static UserscriptBatchRegistry.Result call(UserscriptDownloadCoordinator c,String route,String batch,String... headers){
        return UserscriptDownloadCoordinatorTest.call(c,route,batch,headers);
    }
    static void refuse(UserscriptInstallPolicyStoreTest.Attempt a)throws Exception{UserscriptInstallPolicyStoreTest.refuse(a);}
    public static void main(String[] args)throws Exception{
        Path root=Files.createTempDirectory("usf7");
        try {
            UserscriptBatchRegistry registry=new UserscriptBatchRegistry(root.resolve("registry").toFile());
            Path runs=root.resolve("runs");
            String batch=UserscriptDownloadCoordinatorTest.register(registry,List.of("1:2","3:4","5:6","7:8"));
            String a=job(),b=job(),c=job(),d=job();
            Files.createDirectories(runs);
            // Migration from v6, including an unqualified legacy COMPLETE.
            Files.writeString(runs.resolve(batch+".run"),"cb-usf6\n"+batch+"\n0\n5 0\n"+
                "1:2 REVIEW "+a+" 1 0 0\n3:4 REVIEW "+b+" 1 0 1\n5:6 COMPLETE "+c+" 1 0 2\n7:8 ADMITTED "+d+" 1 0 3\n");
            UserscriptInstallPolicyStore membership=new UserscriptInstallPolicyStore(registry,runs.toFile(),root.resolve("policies").toFile());
            UserscriptOutcomeStore outcomes=new UserscriptOutcomeStore(membership,root.resolve("outcomes").toFile());
            check(outcomes.remember(a,"1","2","INSTALLED",100));
            check(outcomes.remember(b,"3","4","DISCARDED",101));
            check(outcomes.remember(a,"1","2","INSTALLED",100));
            refuse(()->outcomes.remember(a,"1","2","FAILED",102));
            refuse(()->outcomes.remember(a,"3","4","INSTALLED",100));
            check(!outcomes.remember(job(),"1","2","INSTALLED",100));
            check(outcomes.lookup(batch,0,job(),"1","2")==null);
            refuse(()->outcomes.lookup(batch,0,a,"3","4"));
            final Map<String,Observation> live=new HashMap<>();
            Admission adapter=new Admission(){
                public String submit(String job,String mod,String file,String nxm){throw new AssertionError("unexpected credential handoff");}
                public String inspect(String job,String mod,String file){return "BLOCKED";}
                public int activeCount(){return 0;}
                public Observation observe(String id,int index,String job,String mod,String file){
                    if(live.containsKey(job))return live.get(job);
                    try {
                        String saved=outcomes.lookup(id,index,job,mod,file);
                        if("INSTALLED".equals(saved))return new Observation("COMPLETE",Reason.INSTALL_CONFIRMED);
                        if("DISCARDED".equals(saved))return new Observation("CANCELLED",Reason.DISCARDED);
                    }catch(Exception e){return new Observation("BLOCKED",Reason.OUTCOME_UNAVAILABLE);}
                    return new Observation("BLOCKED",Reason.MISSING_RECEIPT);
                }
            };
            UserscriptDownloadCoordinator coordinator=new UserscriptDownloadCoordinator(registry,runs.toFile(),adapter);
            live.put(d,new Observation("BLOCKED",Reason.VERIFY_REQUIRED));
            status(call(coordinator,"POST /usf4/start",batch,"slots","1"),200);
            UserscriptBatchRegistry.Result snapshot=call(coordinator,"GET /usf6/status",batch,"offset","0");
            check(snapshot.body.contains("\"installed\":1,\"discarded\":1,\"unverified\":1"));
            check(snapshot.body.contains("\"reason\":\"VERIFY_REQUIRED\",\"retryable\":false"));
            status(call(coordinator,"POST /usf6/control",batch,"revision",UserscriptBatchManagementTest.revision(snapshot),
                "action","RETRY","index","3","offset","0"),409);
            // Existing batch policy still binds to the original job and index after migration.
            check(membership.find(a,"1","2").index==0);
            check(Files.readString(runs.resolve(batch+".run")).startsWith("cb-usf7\n"));
            // Restart after journal history is gone, old unqualified completion stays unverified.
            coordinator=new UserscriptDownloadCoordinator(registry,runs.toFile(),adapter);
            status(call(coordinator,"POST /usf4/start",batch,"slots","1"),200);
            snapshot=call(coordinator,"GET /usf6/status",batch,"offset","0");
            check(snapshot.body.contains("\"installed\":1,\"discarded\":1,\"unverified\":1"));
            // A corrupt receipt cannot promote another job into installed.
            Files.writeString(root.resolve("outcomes").resolve(batch).resolve("2.outcome"),"corrupt");
            refuse(()->outcomes.lookup(batch,2,c,"5","6"));
            check(!snapshot.body.contains(a)&&!snapshot.body.contains(b));
            System.out.println("USF07 exact retained outcomes, bounded-history recovery, v6 migration, unverified completion, uncertainty refusal and policy compatibility PASS");
        } finally {
            try(Stream<Path> paths=Files.walk(root)){
                for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(p);
            }
        }
    }
}
