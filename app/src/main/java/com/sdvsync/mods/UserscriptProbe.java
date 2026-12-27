package com.sdvsync.mods;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

/** USF02: temporary transport-only listener. No game, account or file access. */
public final class UserscriptProbe {
    public static final int PORT = 38473;
    public static final UserscriptProbe INSTANCE = new UserscriptProbe(PORT, 600_000, 120_000);
    private final int port;
    private final long windowMs, codeMs;
    private final SecureRandom random = new SecureRandom();
    private Session current;

    public UserscriptProbe(int port, long windowMs, long codeMs) {
        this.port = port; this.windowMs = windowMs; this.codeMs = codeMs;
    }
    private static long now() { return System.nanoTime() / 1_000_000L; }
    private String secret(int bytes) {
        byte[] data = new byte[bytes]; random.nextBytes(data);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }
    private static boolean same(String a, String b) {
        return a != null && b != null && MessageDigest.isEqual(
                a.getBytes(StandardCharsets.US_ASCII), b.getBytes(StandardCharsets.US_ASCII));
    }
    private static final class Session {
        ServerSocket server;
        Socket client;
        String code, challenge, token;
        long deadline, codeDeadline, challengeDeadline;
        int guesses, pings;
        final Set<String> nonces = new HashSet<>();
    }
    public static final class Snapshot {
        public final boolean listening, paired;
        public final String code;
        public final long seconds;
        public final int pings;
        Snapshot(boolean listening, boolean paired, String code, long seconds, int pings) {
            this.listening = listening; this.paired = paired; this.code = code;
            this.seconds = seconds; this.pings = pings;
        }
    }
    public synchronized Snapshot snapshot() {
        Session s = current;
        if (s != null && now() >= s.deadline) { stop(); s = null; }
        if (s == null) return new Snapshot(false, false, null, 0, 0);
        return new Snapshot(true, s.token != null, now() < s.codeDeadline ? s.code : null,
                (s.deadline - now() + 999) / 1000, s.pings);
    }
    public synchronized Snapshot start() throws IOException {
        stop();
        Session s = new Session();
        s.server = new ServerSocket();
        try {
            s.server.setReuseAddress(true);
            s.server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 4);
            s.server.setSoTimeout(500);
        } catch (IOException | RuntimeException e) { close(s.server); throw e; }
        s.deadline = now() + windowMs; s.codeDeadline = now() + codeMs;
        s.code = String.valueOf(100_000_000 + random.nextInt(900_000_000));
        current = s;
        Thread t = new Thread(() -> serve(s), "cb-usf02-probe");
        t.setDaemon(true); t.start();
        return snapshot();
    }
    public synchronized int boundPort() { return current == null ? -1 : current.server.getLocalPort(); }
    public synchronized void stop() {
        Session s = current; current = null;
        if (s != null) {
            s.code = s.challenge = s.token = null; s.nonces.clear();
            close(s.client); close(s.server);
        }
    }
    private static void close(Closeable c) { if (c != null) try { c.close(); } catch (IOException ignored) {} }
    private void serve(Session s) {
        try {
            while (true) {
                synchronized (this) {
                    if (current != s || now() >= s.deadline) return;
                }
                Socket c;
                try { c = s.server.accept(); } catch (SocketTimeoutException e) { continue; }
                synchronized (this) {
                    if (current != s) { close(c); return; }
                    s.client = c;
                }
                try (Socket client = c) { handle(s, client); }
                catch (IOException | RuntimeException ignored) { /* Never log secrets. */ }
                finally { synchronized (this) { if (s.client == c) s.client = null; } }
            }
        } catch (IOException ignored) {
        } finally { synchronized (this) { if (current == s) stop(); } }
    }
    private static String line(Socket c, InputStream in, long deadline) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (out.size() < 1024) {
            long left = deadline - now();
            if (left <= 0) throw new SocketTimeoutException();
            c.setSoTimeout((int) Math.min(left, 1000));
            int b = in.read();
            if (b == '\r') {
                if (in.read() != '\n') throw new IOException("format");
                return new String(out.toByteArray(), StandardCharsets.US_ASCII);
            }
            if (b < 32 || b > 126) throw new IOException("format");
            out.write(b);
        }
        throw new IOException("size");
    }
    private void handle(Session s, Socket c) throws IOException {
        if (!c.getInetAddress().isLoopbackAddress()) return;
        long deadline = Math.min(s.deadline, now() + 2500);
        InputStream in = new BufferedInputStream(c.getInputStream());
        String[] req = line(c, in, deadline).split(" ", -1);
        if (req.length != 3 || !req[2].equals("HTTP/1.1")) return;
        Map<String,String> h = new HashMap<>();
        int bytes = 0;
        while (true) {
            String l = line(c, in, deadline);
            bytes += l.length() + 2;
            if (bytes > 8192 || h.size() > 40) return;
            if (l.isEmpty()) break;
            int i = l.indexOf(':');
            if (i <= 0) return;
            String k = l.substring(0,i).toLowerCase(Locale.ROOT);
            if (!k.matches("[a-z0-9-]+") || h.put(k,l.substring(i+1).trim()) != null) {
                reply(c,403,"{\"error\":\"refused\"}"); return;
            }
        }
        String origin = h.get("origin");
        if (!("127.0.0.1:" + s.server.getLocalPort()).equals(h.get("host"))
                || (origin != null && !origin.matches("moz-extension://[0-9a-fA-F-]{36}"))
                || h.containsKey("transfer-encoding") || h.containsKey("cookie")
                || !"0".equals(h.getOrDefault("content-length","0"))) {
            reply(c,403,"{\"error\":\"refused\"}"); return;
        }
        synchronized (this) {
            if (current != s || now() >= s.deadline) { reply(c,503,"{\"error\":\"expired\"}"); return; }
            String route = req[0] + " " + req[1];
            switch (route) {
                case "GET /usf2/hello":
                    if (s.code == null || now() >= s.codeDeadline) { reply(c,403,"{\"error\":\"closed\"}"); break; }
                    s.challenge = secret(24); s.challengeDeadline = now() + 30_000;
                    reply(c,200,"{\"protocol\":\"cb-usf2\",\"challenge\":\"" + s.challenge + "\"}"); break;
                case "POST /usf2/pair":
                    boolean valid = s.code != null && now() < s.codeDeadline && s.guesses < 5
                        && now() < s.challengeDeadline && same(s.challenge,h.get("x-cb-challenge"))
                        && same(s.code,h.get("x-cb-code"));
                    s.challenge = null;
                    if (!valid) {
                        if (++s.guesses >= 5) s.code = null;
                        reply(c,403,"{\"error\":\"pair_refused\"}"); break;
                    }
                    s.code = null; s.token = secret(32);
                    reply(c,200,"{\"protocol\":\"cb-usf2\",\"token\":\"" + s.token
                            + "\",\"ttl_ms\":" + Math.max(0,s.deadline-now()) + "}"); break;
                case "GET /usf2/ping":
                case "POST /usf2/revoke":
                    String nonce = h.getOrDefault("x-cb-nonce","");
                    if (s.token == null || !same("Bearer " + s.token,h.get("authorization"))
                            || !nonce.matches("[A-Za-z0-9_-]{32}")
                            || (route.endsWith("/ping") && s.nonces.size() >= 64)
                            || !s.nonces.add(nonce)) {
                        reply(c,401,"{\"error\":\"unauthorized\"}"); break;
                    }
                    if (route.endsWith("/revoke")) {
                        s.token = null; s.nonces.clear();
                        reply(c,200,"{\"revoked\":true}"); stop();
                    } else {
                        s.pings++;
                        reply(c,200,"{\"protocol\":\"cb-usf2\",\"nonce\":\"" + nonce
                                + "\",\"pings\":" + s.pings + "}");
                    }
                    break;
                default: reply(c,404,"{\"error\":\"unknown_route\"}");
            }
        }
    }
    private static void reply(Socket c, int status, String body) throws IOException {
        byte[] data = body.getBytes(StandardCharsets.US_ASCII);
        String head = "HTTP/1.1 " + status + " " + (status == 200 ? "OK" : "Refused")
                + "\r\nContent-Type: application/json\r\nCache-Control: no-store\r\n"
                + "X-Content-Type-Options: nosniff\r\nConnection: close\r\nContent-Length: "
                + data.length + "\r\n\r\n";
        OutputStream out = c.getOutputStream(); out.write(head.getBytes(StandardCharsets.US_ASCII));
        out.write(data); out.flush();
    }
}
