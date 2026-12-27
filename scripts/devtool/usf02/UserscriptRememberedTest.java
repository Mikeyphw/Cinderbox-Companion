import com.sdvsync.mods.*;
import java.io.File;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

public class UserscriptRememberedTest {
    static void check(boolean ok) { if(!ok)throw new AssertionError(); }
    static String request(UserscriptProbe p,String method,String route,String headers,int code)throws Exception{
        String r=UserscriptProbeTest.http(p.boundPort(),method,"/usf2/"+route,headers);
        UserscriptProbeTest.status(r,code);return r;
    }
    static String auth(String t,String n){return UserscriptProbeTest.auth(t,n.repeat(32));}
    static String proof(String grant,String challenge)throws Exception{
        Mac mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(
            MessageDigest.getInstance("SHA-256").digest(grant.getBytes(StandardCharsets.US_ASCII)),"HmacSHA256"));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(
            ("cb-usf09-reconnect:"+challenge).getBytes(StandardCharsets.US_ASCII)));
    }
    public static void main(String[] args)throws Exception{
        check(UserscriptProbe.isWakeUri("cinderbox-companion://userscript/connect"));
        for(String uri:new String[]{null,"cinderbox-companion://userscript/connect?batch=1",
            "cinderbox-companion://userscript/connect#token","cinderbox-companion://userscript/connect/",
            "cinderbox-companion://evil/connect","nxm://stardewvalley/mods/1/files/2"})
            check(!UserscriptProbe.isWakeUri(uri));
        Path root=Files.createTempDirectory("cb-usf09");
        File directory=root.resolve("registry").toFile(),runs=root.resolve("runs").toFile(),trust=root.resolve("trust").toFile();
        UserscriptDownloadCoordinator.Admission adapter=new UserscriptDownloadCoordinator.Admission(){
            public String submit(String j,String m,String f,String n){throw new AssertionError();}
            public String inspect(String j,String m,String f){return "BLOCKED";}
            public int activeCount(){return 0;}
        };
        UserscriptProbe p=new UserscriptProbe(0,10000,5000), restarted=new UserscriptProbe(0,10000,5000);
        try{
            check(!p.hasRememberedBrowser(trust));
            String code=p.startRememberedDownloads(directory,runs,adapter,trust).code;
            String challenge=UserscriptProbeTest.field(request(p,"GET","hello","",200),"challenge");
            String pair=request(p,"POST","pair","X-CB-Code: "+code+"\r\nX-CB-Challenge: "+challenge+"\r\n",200);
            String grant=UserscriptProbeTest.field(pair,"grant"),token=UserscriptProbeTest.field(pair,"token");
            check(p.hasRememberedBrowser(trust)&&p.snapshot().seconds==-1&&!Files.readString(trust.toPath()).contains(grant));
            request(p,"GET","ping",auth(token,"a"),200);
            p.stop();
            restarted.resumeRememberedDownloads(directory,runs,adapter,trust);
            check(restarted.snapshot().listening&&restarted.snapshot().code==null);
            request(restarted,"GET","ping",auth(token,"b"),401);
            challenge=UserscriptProbeTest.field(request(restarted,"GET","reconnect-hello","",200),"challenge");
            request(restarted,"POST","reconnect","X-CB-Challenge: "+challenge+"\r\nX-CB-Proof: "+"x".repeat(43)+"\r\n",403);
            challenge=UserscriptProbeTest.field(request(restarted,"GET","reconnect-hello","",200),"challenge");
            String headers="X-CB-Challenge: "+challenge+"\r\nX-CB-Proof: "+proof(grant,challenge)+"\r\n";
            token=UserscriptProbeTest.field(request(restarted,"POST","reconnect",headers,200),"token");
            request(restarted,"POST","reconnect",headers,403);
            request(restarted,"GET","ping",auth(token,"c"),200);
            request(restarted,"POST","revoke",auth(token,"d"),200);
            check(!restarted.hasRememberedBrowser(trust)&&!restarted.snapshot().listening);
            restarted.resumeRememberedDownloads(directory,runs,adapter,trust);
            check(!restarted.snapshot().listening);
        }finally{p.stop();restarted.stop();}
        System.out.println("USF09 remembered browser PASS: restart, proof, wrong proof, replay, revoke");
    }
}
