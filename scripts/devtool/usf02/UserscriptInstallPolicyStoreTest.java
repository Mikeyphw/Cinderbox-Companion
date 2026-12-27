import com.sdvsync.mods.*;
import com.sdvsync.mods.UserscriptInstallPolicyStore.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

public class UserscriptInstallPolicyStoreTest {
    static void check(boolean ok) { if(!ok) throw new AssertionError(); }
    interface Attempt { void run() throws Exception; }
    static void refuse(Attempt action) throws Exception {
        try { action.run(); } catch(java.io.IOException | IllegalArgumentException expected) { return; }
        throw new AssertionError("unsafe operation accepted");
    }
    static void runFile(Path runs,String id,String... rows) throws Exception {
        Files.createDirectories(runs);
        Files.writeString(runs.resolve(id+".run"),"cb-usf4\n"+id+"\n0\n"+String.join("\n",rows)+"\n");
    }
    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory("usf5");
        try {
            Path runs=root.resolve("runs"), policies=root.resolve("policies");
            UserscriptBatchRegistry registry=new UserscriptBatchRegistry(root.resolve("registry").toFile());
            String a=UserscriptDownloadCoordinatorTest.register(registry,List.of("1:2","3:4","5:6"));
            String b=UserscriptDownloadCoordinatorTest.register(registry,List.of("1:2"));
            String j1=UUID.randomUUID().toString(),j2=UUID.randomUUID().toString(),j3=UUID.randomUUID().toString(),j4=UUID.randomUUID().toString();
            String d1="a".repeat(64),d2="b".repeat(64);
            runFile(runs,a,"1:2 REVIEW "+j1+" 1 0","3:4 READY - 0 0","5:6 READY - 0 0");
            runFile(runs,b,"1:2 REVIEW "+j4+" 1 0");
            UserscriptInstallPolicyStore s=new UserscriptInstallPolicyStore(registry,runs.toFile(),policies.toFile());
            Membership m1=s.find(j1,"1","2"),m4=s.find(j4,"1","2");
            check(m1.index==0&&m1.total==3&&m4.batchId.equals(b));
            check(s.find(UUID.randomUUID().toString(),"1","2")==null);
            refuse(()->s.find(j1,"3","4"));
            Snapshot initial=s.read(m1,d1);
            check(initial.effectiveMode().equals("ASK")&&initial.effectiveCategory().isEmpty());
            Snapshot after=s.commit(initial.edit(Edit.DEFAULT_MODE,null,"MERGE_FILES"));
            after=s.commit(after.edit(Edit.DEFAULT_CATEGORY,null,"Content Packs/Visuals"));
            refuse(()->s.commit(initial.edit(Edit.ARCHIVE_MODE,null,"CLEAN_REPLACE")));
            refuse(()->initial.edit(Edit.DEFAULT_CATEGORY,null,"../escape"));
            refuse(()->initial.edit(Edit.ARCHIVE_CATEGORY,null,"Visuals/.hidden"));
            refuse(()->initial.edit(Edit.MOD_MODE,"Test.Mod","ASK"));
            after=s.commit(after.edit(Edit.ARCHIVE_MODE,null,"CLEAN_REPLACE"));
            after=s.commit(after.edit(Edit.ARCHIVE_CATEGORY,null,""));
            after=s.commit(after.edit(Edit.MOD_MODE,"Test.Mod","MERGE_FILES"));
            check(after.effectiveMode().equals("CLEAN_REPLACE")&&after.effectiveCategory().isEmpty());
            check(after.modModes.get("test.mod").equals("MERGE_FILES"));
            Snapshot changed=s.read(m1,d2);
            check(changed.effectiveMode().equals("MERGE_FILES")&&changed.modModes.isEmpty()&&changed.effectiveCategory().equals("Content Packs/Visuals"));
            check(s.read(m4,d1).effectiveMode().equals("ASK"));
            // Future downloads admitted after choice and process restart inherit defaults.
            runFile(runs,a,"1:2 COMPLETE "+j1+" 1 0","3:4 REVIEW "+j2+" 1 0","5:6 REVIEW "+j3+" 1 0");
            UserscriptInstallPolicyStore restarted=new UserscriptInstallPolicyStore(registry,runs.toFile(),policies.toFile());
            Membership m2=restarted.find(j2,"3","4"),m3=restarted.find(j3,"5","6");
            Snapshot future=restarted.read(m2,d2);
            check(future.effectiveMode().equals("MERGE_FILES")&&future.effectiveCategory().equals("Content Packs/Visuals"));
            check(restarted.read(m1,d1).modModes.get("test.mod").equals("MERGE_FILES"));
            future=restarted.commit(future.edit(Edit.ARCHIVE_MODE,null,"ASK"));
            check(future.effectiveMode().equals("ASK")&&restarted.read(m3,d1).effectiveMode().equals("MERGE_FILES"));
            future=restarted.commit(future.edit(Edit.DEFAULT_MODE,null,"ASK"));
            check(restarted.read(m3,d1).effectiveMode().equals("ASK")&&restarted.read(m1,d1).effectiveMode().equals("CLEAN_REPLACE"));
            Snapshot cleared=restarted.commit(restarted.read(m1,d1).edit(Edit.CLEAR_MOD_MODES,null,null));
            check(cleared.modModes.isEmpty());
            Path policy=policies.resolve(a+".policy");
            Files.writeString(policy,"corrupt");
            refuse(()->restarted.read(m1,d1));
            runFile(runs,b,"1:2 REVIEW "+j1+" 1 0");
            refuse(()->restarted.find(j1,"1","2"));
            runFile(runs,b,"1:9 REVIEW "+j4+" 1 0");
            refuse(()->restarted.find(j3,"5","6"));
            System.out.println("USF05 policy scope, durable inheritance, archive and manifest overrides, stale revision, identity and corrupt-state refusal PASS");
        } finally {
            try(Stream<Path> paths=Files.walk(root)) {
                for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.deleteIfExists(p);
            }
        }
    }
}
