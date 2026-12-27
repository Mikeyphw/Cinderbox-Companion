import com.sdvsync.mods.UserscriptProbe;
import com.sdvsync.mods.UserscriptDownloadCoordinator;
import java.util.*;
import java.io.*;
import java.nio.file.*;
import java.util.Comparator;
import java.util.stream.Stream;

/** Test fixture only: uses synthetic private temp directory, never the Android game. */
public class UserscriptBatchFixtureServer {
    public static void main(String[] args) throws Exception {
        Path path=Files.createTempDirectory("cb-usf3-wire");
        UserscriptProbe probe=new UserscriptProbe(UserscriptProbe.PORT,30000,10000);
        try {
            if(args.length>0 && args[0].equals("downloads")) {
                UserscriptDownloadCoordinator.Admission fake = new UserscriptDownloadCoordinator.Admission() {
                    final Set<String> jobs = new HashSet<>();
                    public String submit(String job,String mod,String file,String nxm) {
                        if(!nxm.startsWith("nxm://stardewvalley/mods/"+mod+"/files/"+file+"?")) return "INVALID";
                        if(!jobs.add(job)) throw new AssertionError("duplicate job");
                        return "ACCEPTED";
                    }
                    public String inspect(String job,String mod,String file) { return jobs.contains(job)?"REVIEW":"BLOCKED"; }
                    public int activeCount(){return 0;}
                };
                System.out.println(probe.startBatchDownloads(path.resolve("registry").toFile(),path.resolve("runs").toFile(),fake).code);
            } else System.out.println(probe.startBatchRegistration(path.toFile()).code);
            System.out.flush();
            new BufferedReader(new InputStreamReader(System.in)).readLine();
        } finally {
            probe.stop();
            try(Stream<Path> paths=Files.walk(path)) {
                for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.deleteIfExists(p);
            }
        }
    }
}
