import com.sdvsync.mods.UserscriptBatchRegistry;
import com.sdvsync.mods.UserscriptProbe;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;

public class UserscriptBatchRegistryTest {
    static void check(boolean b) { if(!b) throw new AssertionError(); }
    static Map<String,String> headers(String id, String... pairs) {
        Map<String,String> h=new HashMap<>(); h.put("x-cb-batch",id);
        for(int i=0;i<pairs.length;i+=2) h.put("x-cb-"+pairs[i],pairs[i+1]);
        return h;
    }
    static UserscriptBatchRegistry.Result call(UserscriptBatchRegistry r,String route,String id,String... pairs) {
        return r.handle(route,headers(id,pairs));
    }
    static void status(UserscriptBatchRegistry.Result result,int expected) {
        if(result.status!=expected) throw new AssertionError("Expected "+expected+" got "+result.status);
    }
    static void status(String result,int expected) { UserscriptProbeTest.status(result,expected); }
    static String request(int port,String method,String path,String token,int seq,String extra) throws Exception {
        return UserscriptProbeTest.http(port,method,path,UserscriptProbeTest.auth(token,String.format("%032x",seq))+extra);
    }
    static String pair(UserscriptProbe p,String code) throws Exception {
        int port=p.boundPort();
        String hello=UserscriptProbeTest.http(port,"GET","/usf2/hello","");
        String c=UserscriptProbeTest.field(hello,"challenge");
        return UserscriptProbeTest.field(UserscriptProbeTest.http(port,"POST","/usf2/pair",
            "X-CB-Code: "+code+"\r\nX-CB-Challenge: "+c+"\r\n"),"token");
    }
    public static void main(String[] args) throws Exception {
        Path root=Files.createTempDirectory("usf3-test");
        try {
            UserscriptBatchRegistry r=new UserscriptBatchRegistry(root.toFile());
            List<String> items=Arrays.asList("1:2","1:3","4:5");
            String id=UserscriptBatchRegistry.digest(items);
            status(call(r,"POST /usf3/begin","../unsafe","total","3"),400);
            status(call(r,"POST /usf3/begin",id,"total","501"),400);
            status(call(r,"POST /usf3/begin",id,"total","3"),200);
            status(call(r,"POST /usf3/begin",id,"total","4"),409);
            status(call(r,"POST /usf3/commit",id),409);
            status(call(r,"POST /usf3/page",id,"offset","1","items","1:2"),409);
            status(call(r,"POST /usf3/page",id,"offset","0","items","1:2,1:2"),400);
            status(call(r,"POST /usf3/page",id,"offset","0","items","1:2,1:3"),200);
            status(call(r,"POST /usf3/page",id,"offset","0","items","1:2,1:3"),200);
            status(call(r,"POST /usf3/page",id,"offset","0","items","1:9"),409);
            status(call(r,"POST /usf3/page",id,"offset","2","items","1:2"),409);
            status(call(r,"POST /usf3/page",id,"offset","2","items","4:5"),200);
            r=new UserscriptBatchRegistry(root.toFile());
            check(r.summary().staging==1 && r.summary().registered==0);
            status(call(r,"POST /usf3/commit",id),200);
            status(call(r,"POST /usf3/commit",id),200);
            status(call(r,"POST /usf3/page",id,"offset","0","items","1:2,1:3"),200);
            UserscriptBatchRegistry.Result page=call(r,"GET /usf3/status",id,"offset","1");
            status(page,200); check(page.body.contains("\"items\":\"1:3,4:5\""));
            r=new UserscriptBatchRegistry(root.toFile());
            check(r.summary().registered==1 && r.summary().staging==0);
            String wrong=UserscriptBatchRegistry.digest(List.of("9:9"));
            status(call(r,"POST /usf3/begin",wrong,"total","1"),200);
            status(call(r,"POST /usf3/page",wrong,"offset","0","items","10:10"),200);
            status(call(r,"POST /usf3/commit",wrong),409);
            // Authenticated registration cannot be accessed through diagnostic-only session.
            UserscriptProbe probe=new UserscriptProbe(0,30000,10000);
            try {
                String token=pair(probe,probe.start().code);
                int port=probe.boundPort(); String header="X-CB-Batch: "+id+"\r\nX-CB-Offset: 0\r\n";
                status(request(port,"GET","/usf3/status",token,1,header),403);
                token=pair(probe,probe.startBatchRegistration(root.toFile()).code);
                port=probe.boundPort();
                status(UserscriptProbeTest.http(port,"GET","/usf3/status",header),401);
                status(request(port,"GET","/usf3/status",token,1,header),200);
                status(request(port,"GET","/usf3/status",token,1,header),401);
                status(request(port,"GET","/usf3/status",token,2,header+"Origin: https://www.nexusmods.com\r\n"),403);
                probe.stop();
            } finally { probe.stop(); }
            // 32 durable records = bounded admission; existing batch remains readable.
            for(int i=0;i<30;i++) {
                String next=UserscriptBatchRegistry.digest(List.of("100:"+ (i+1)));
                status(call(r,"POST /usf3/begin",next,"total","1"),200);
            }
            status(call(r,"POST /usf3/begin",UserscriptBatchRegistry.digest(List.of("999:1")),"total","1"),429);
            status(call(r,"POST /usf3/begin",id,"total","3"),200);
            Files.writeString(root.resolve(id+".batch"),"bad");
            status(call(r,"GET /usf3/status",id,"offset","0"),503);
            check(!Files.exists(root.resolve("../unsafe.batch")));
            System.out.println("USF03 registry and authenticated socket tests PASS");
        } finally {
            try(Stream<Path> paths=Files.walk(root)) {
                for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new)) Files.deleteIfExists(p);
            }
        }
    }
}
