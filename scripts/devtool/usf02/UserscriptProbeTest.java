import com.sdvsync.mods.UserscriptProbe;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.regex.*;

public class UserscriptProbeTest {
    static void check(boolean c) { if (!c) throw new AssertionError(); }
    static String http(int port,String method,String path,String extra) throws Exception {
        try(Socket s = new Socket("127.0.0.1",port)) {
            s.setSoTimeout(3000);
            String request = method + " " + path + " HTTP/1.1\r\nHost: 127.0.0.1:" + port
                + "\r\n" + extra + "\r\n";
            s.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            return new String(s.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
        }
    }
    static String field(String response,String name) {
        Matcher m=Pattern.compile("\"" + name + "\":\"([A-Za-z0-9_-]+)\"").matcher(response);
        check(m.find()); return m.group(1);
    }
    static void status(String response,int status) {
        if(!response.startsWith("HTTP/1.1 "+status+" ")) throw new AssertionError("Unexpected status " + response.split("\r\n")[0]);
    }
    static String auth(String token,String nonce) {
        return "Authorization: Bearer "+token+"\r\nX-CB-Nonce: "+nonce+"\r\n";
    }
    public static void main(String[] args) throws Exception {
        UserscriptProbe p = new UserscriptProbe(0,10000,5000);
        try {
            check(!p.snapshot().listening);
            String code=p.start().code;
            int port=p.boundPort();
            status(http(port,"GET","/usf2/hello","Origin: https://www.nexusmods.com\r\n"),403);
            status(http(port,"GET","/usf2/hello","Host: evil\r\n"),403);
            status(http(port,"GET","/usf2/hello","Cookie: unwanted=1\r\n"),403);
            status(http(port,"GET","/usf2/ping",""),401);
            status(http(port,"POST","/v1/handoff",""),404);
            String hello=http(port,"GET","/usf2/hello","Origin: moz-extension://12345678-1234-1234-1234-123456789abc\r\n");
            status(hello,200);
            String challenge=field(hello,"challenge");
            String pair=http(port,"POST","/usf2/pair","X-CB-Code: "+code+"\r\nX-CB-Challenge: "+challenge+"\r\n");
            status(pair,200); String token=field(pair,"token");
            check(p.snapshot().paired && p.snapshot().code==null);
            String nonce="a".repeat(32);
            String ping=http(port,"GET","/usf2/ping",auth(token,nonce));
            status(ping,200); check(field(ping,"nonce").equals(nonce)); check(p.snapshot().pings==1);
            status(http(port,"GET","/usf2/ping",auth(token,nonce)),401);
            status(http(port,"GET","/usf2/ping",auth("wrong","b".repeat(32))),401);
            status(http(port,"POST","/usf2/pair","X-CB-Code: "+code+"\r\nX-CB-Challenge: "+challenge+"\r\n"),403);
            status(http(port,"POST","/usf2/revoke",auth(token,"c".repeat(32))),200);
            check(!p.snapshot().listening);
            p.start(); port=p.boundPort();
            for(int i=0;i<5;i++) {
                challenge=field(http(port,"GET","/usf2/hello",""),"challenge");
                status(http(port,"POST","/usf2/pair","X-CB-Code: invalid\r\nX-CB-Challenge: "+challenge+"\r\n"),403);
            }
            check(p.snapshot().code==null);
            status(http(port,"GET","/usf2/hello",""),403);
            p.stop();
            p.start(); check(p.snapshot().code!=null);
        } finally { p.stop(); }
        UserscriptProbe expiry=new UserscriptProbe(0,1000,100);
        try {
            expiry.start(); Thread.sleep(200); check(expiry.snapshot().code==null);
            Thread.sleep(1000); check(!expiry.snapshot().listening);
        } finally { expiry.stop(); }
        System.out.println("USF02 socket tests PASS: handshake, auth, replay, refusal, revoke, lockout, expiration");
    }
}
