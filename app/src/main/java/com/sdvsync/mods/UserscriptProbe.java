package com.sdvsync.mods;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.stream.Stream;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.*;

/** USF02/03: temporary authenticated listener, optional identity-only batch admission. */
public final class UserscriptProbe {
    public static final int PORT = 38473;
    public static final String WAKE_URI = "cinderbox-companion://userscript/connect";
    /** Exact, credential-free wake signal. Never authority for registration or admission. */
    public static boolean isWakeUri(String value) { return WAKE_URI.equals(value); }

    public static final UserscriptProbe INSTANCE = new UserscriptProbe(PORT, 600_000, 120_000);
    private final int port;
    private final long windowMs, codeMs;
    private final SecureRandom random = new SecureRandom();
    private Session current;
    private UserscriptDownloadCoordinator offlineCoordinator;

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
        String code, challenge, token, reconnectChallenge;
        long deadline, codeDeadline, challengeDeadline, tokenDeadline, reconnectDeadline;
        File trust;
        int guesses, pings;
        UserscriptBatchRegistry registry;
        UserscriptDownloadCoordinator coordinator;
        final Set<String> nonces = new HashSet<>();
    }
    public static final class Snapshot {
        public final boolean listening, paired, batchEnabled, downloadsEnabled, remembered;
        public final String code;
        public final long seconds;
        public final int pings;
        Snapshot(boolean listening, boolean paired, String code, long seconds, int pings, boolean batchEnabled, boolean downloadsEnabled, boolean remembered) {
            this.listening = listening; this.paired = paired; this.code = code;
            this.seconds = seconds; this.pings = pings; this.batchEnabled = batchEnabled; this.downloadsEnabled = downloadsEnabled; this.remembered = remembered;
        }
    }
    public synchronized Snapshot snapshot() {
        Session s = current;
        if (s != null && now() >= s.deadline) { stop(); s = null; }
        if (s == null) return new Snapshot(false, false, null, 0, 0, false, false, false);
        return new Snapshot(true, s.token != null && now() < s.tokenDeadline, now() < s.codeDeadline ? s.code : null,
                s.deadline == Long.MAX_VALUE ? -1 : (s.deadline - now() + 999) / 1000, s.pings, s.registry != null, s.coordinator != null, s.trust != null);
    }
    public synchronized Snapshot start() throws IOException { return startSession(null,null,null); }
    public synchronized Snapshot startBatchRegistration(File privateDirectory) throws IOException {
        stop();
        UserscriptBatchRegistry registry = new UserscriptBatchRegistry(privateDirectory);
        registry.summary(); // refuse unreadable or corrupt private state before opening the listener
        return startSession(registry,null,null);
    }
    public synchronized Snapshot startBatchDownloads(File privateDirectory, File runs,
            UserscriptDownloadCoordinator.Admission admission) throws IOException {
        stop();
        UserscriptBatchRegistry registry = new UserscriptBatchRegistry(privateDirectory);
        registry.summary();
        Snapshot result=startSession(registry,new UserscriptDownloadCoordinator(registry,runs,admission),null);
        offlineCoordinator=null; // only one writable coordinator at a time
        return result;
    }
    /** The grant verifier is stored only in the native no-backup private directory. */
    public synchronized boolean hasRememberedBrowser(File trust) throws IOException {
        return readVerifier(trust) != null;
    }
    private static String readVerifier(File file) throws IOException {
        Path p = file.toPath();
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) || Files.size(p) != 64)
            throw new IOException("invalid remembered browser");
        String value = new String(Files.readAllBytes(p), StandardCharsets.US_ASCII);
        if (!value.matches("[0-9a-f]{64}")) throw new IOException("invalid remembered browser");
        return value;
    }
    private static String verifier(String grant) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(grant.getBytes(StandardCharsets.US_ASCII));
            StringBuilder result = new StringBuilder();
            for (byte b : digest) result.append(String.format(Locale.ROOT,"%02x",b & 255));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
    private static String reconnectProof(String hash, String challenge) {
        try {
            byte[] key = new byte[32];
            for (int i=0;i<key.length;i++) key[i]=(byte)Integer.parseInt(hash.substring(i*2,i*2+2),16);
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(key,"HmacSHA256"));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(
                mac.doFinal(("cb-usf09-reconnect:"+challenge).getBytes(StandardCharsets.US_ASCII)));
        } catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
    }
    private static void persistVerifier(File file, String grant) throws IOException {
        Path p = file.toPath(), parent = p.toAbsolutePath().getParent();
        Files.createDirectories(parent);
        Path tmp = Files.createTempFile(parent,"cb-trust-",".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(tmp.toFile())) {
                out.write(verifier(grant).getBytes(StandardCharsets.US_ASCII)); out.getFD().sync();
            }
            Files.move(tmp,p,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(tmp); }
    }
    public synchronized Snapshot startRememberedDownloads(File directory, File runs,
            UserscriptDownloadCoordinator.Admission admission, File trust) throws IOException {
        if (current != null && trust.equals(current.trust) && now() < current.deadline
                && (current.code != null && now() < current.codeDeadline || readVerifier(trust) != null))
            return snapshot();
        UserscriptBatchRegistry registry = new UserscriptBatchRegistry(directory);
        registry.summary();
        Snapshot result = startSession(registry,new UserscriptDownloadCoordinator(registry,runs,admission),trust);
        offlineCoordinator = null;
        return result;
    }
    public synchronized void resumeRememberedDownloads(File directory, File runs,
            UserscriptDownloadCoordinator.Admission admission, File trust) throws IOException {
        if (readVerifier(trust) != null && current == null)
            startRememberedDownloads(directory,runs,admission,trust);
    }
    public synchronized void revokeRemembered(File trust) throws IOException {
        stop(); Files.deleteIfExists(trust.toPath());
    }
    private String issueToken(Session s) {
        s.token = secret(32); s.tokenDeadline = Math.min(s.deadline,now()+windowMs);
        s.nonces.clear(); s.pings = 0;
        return "\"protocol\":\"cb-usf2\",\"token\":\"" + s.token
            + "\",\"ttl_ms\":" + Math.max(0,s.tokenDeadline-now());
    }
    private Snapshot startSession(UserscriptBatchRegistry registry, UserscriptDownloadCoordinator coordinator, File trust) throws IOException {
        stop();
        Session s = new Session();
        s.registry = registry; s.coordinator = coordinator; s.trust = trust;
        boolean remembered = trust != null && readVerifier(trust) != null;
        s.server = new ServerSocket();
        try {
            s.server.setReuseAddress(true);
            s.server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 4);
            s.server.setSoTimeout(500);
        } catch (IOException | RuntimeException e) { close(s.server); throw e; }
        s.deadline = now() + windowMs; s.codeDeadline = now() + codeMs;
        s.code = remembered ? null : String.valueOf(100_000_000 + random.nextInt(900_000_000));
        if (remembered) s.deadline = Long.MAX_VALUE;
        current = s;
        Thread t = new Thread(() -> serve(s), "cb-usf02-probe");
        t.setDaemon(true); t.start();
        return snapshot();
    }
    private UserscriptDownloadCoordinator localCoordinator() {
        if(current!=null&&now()>=current.deadline)stop();
        return current!=null&&current.coordinator!=null?current.coordinator:offlineCoordinator;
    }
    public synchronized UserscriptBatchRegistry.Result batchStatus(int offset) {
        UserscriptDownloadCoordinator coordinator=localCoordinator();
        return coordinator==null?new UserscriptBatchRegistry.Result(409,"{}"):coordinator.localStatus(offset);
    }
    public synchronized UserscriptBatchRegistry.Result batchControl(String batch,String revision,String action,int index,int offset) {
        UserscriptDownloadCoordinator coordinator=localCoordinator();
        return coordinator==null?new UserscriptBatchRegistry.Result(409,"{}"):coordinator.localControl(batch,revision,action,index,offset);
    }
    /** Only local app UI can enumerate saved run identities; no browser endpoint. */
    public synchronized List<String> savedRuns(File directory,File runs) throws IOException {
        Path root=runs.toPath();
        if(!Files.exists(root,LinkOption.NOFOLLOW_LINKS))return Collections.emptyList();
        if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS))throw new IOException("invalid runs");
        UserscriptBatchRegistry registry=new UserscriptBatchRegistry(directory);
        List<String> ids=new ArrayList<>();
        try(Stream<Path> stream=Files.list(root)) {
            Iterator<Path> iterator=stream.iterator();
            while(iterator.hasNext()) {
                Path path=iterator.next();String name=path.getFileName().toString();
                if(!name.endsWith(".run"))continue;
                if(ids.size()>=UserscriptBatchRegistry.MAX_BATCHES||!name.matches("[0-9a-f]{64}\\.run")||
                    !Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))throw new IOException("invalid run identity");
                String id=name.substring(0,64);
                if(registry.registeredItems(id)==null)throw new IOException("unregistered run");
                ids.add(id);
            }
        }
        Collections.sort(ids);return ids;
    }
    public synchronized UserscriptBatchRegistry.Result openSavedBatch(File directory,File runs,
        UserscriptDownloadCoordinator.Admission admission,String id) throws IOException {
        localCoordinator(); // expire old connection before changing coordinator
        if(current!=null&&current.coordinator!=null)return new UserscriptBatchRegistry.Result(409,"{}");
        if(!savedRuns(directory,runs).contains(id))return new UserscriptBatchRegistry.Result(409,"{}");
        UserscriptDownloadCoordinator candidate=new UserscriptDownloadCoordinator(new UserscriptBatchRegistry(directory),runs,admission);
        Map<String,String> headers=new HashMap<>();headers.put("x-cb-batch",id);headers.put("x-cb-slots","1");
        UserscriptBatchRegistry.Result result=candidate.handle("POST /usf4/start",headers);
        if(result.status!=200)return result;
        offlineCoordinator=candidate;
        return candidate.localStatus(0);
    }
    public synchronized int boundPort() { return current == null ? -1 : current.server.getLocalPort(); }
    public synchronized void stop() {
        Session s = current; current = null;
        if (s != null) {
            if(s.coordinator!=null)offlineCoordinator=s.coordinator;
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
                    reply(c,200,"{\"protocol\":\"cb-usf2\",\"challenge\":\"" + s.challenge + "\",\"remembered\":" + (s.trust != null) + "}"); break;
                case "POST /usf2/pair":
                    boolean valid = s.code != null && now() < s.codeDeadline && s.guesses < 5
                        && now() < s.challengeDeadline && same(s.challenge,h.get("x-cb-challenge"))
                        && same(s.code,h.get("x-cb-code"));
                    s.challenge = null;
                    if (!valid) {
                        if (++s.guesses >= 5) s.code = null;
                        reply(c,403,"{\"error\":\"pair_refused\"}"); break;
                    }
                    s.code = null;
                    String grant = null;
                    if (s.trust != null) {
                        grant = secret(32);
                        try { persistVerifier(s.trust, grant); }
                        catch (IOException e) { reply(c,503,"{\"error\":\"trust_unavailable\"}"); break; }
                        s.deadline = Long.MAX_VALUE;
                    }
                    reply(c,200,"{" + issueToken(s) + (grant == null ? "" : ",\"grant\":\"" + grant + "\"") + "}"); break;
                case "GET /usf2/reconnect-hello":
                    if (s.trust == null || readVerifier(s.trust) == null) {
                        reply(c,403,"{\"error\":\"connection_refused\"}"); break;
                    }
                    s.reconnectChallenge = secret(24); s.reconnectDeadline = now()+30_000;
                    reply(c,200,"{\"protocol\":\"cb-usf2\",\"challenge\":\"" + s.reconnectChallenge + "\"}"); break;
                case "POST /usf2/reconnect":
                    String supplied = h.get("x-cb-proof"), challenge = s.reconnectChallenge;
                    s.reconnectChallenge = null;
                    String hash = s.trust == null ? null : readVerifier(s.trust);
                    if (hash == null || challenge == null || now() >= s.reconnectDeadline ||
                            !same(challenge,h.get("x-cb-challenge")) || supplied == null ||
                            !supplied.matches("[A-Za-z0-9_-]{43}") ||
                            !same(reconnectProof(hash,challenge),supplied)) {
                        reply(c,403,"{\"error\":\"connection_refused\"}"); break;
                    }
                    reply(c,200,"{" + issueToken(s) + "}"); break;
                case "GET /usf2/ping":
                case "POST /usf2/revoke":
                case "POST /usf3/begin":
                case "POST /usf3/page":
                case "POST /usf3/commit":
                case "GET /usf3/status":
                case "POST /usf4/start":
                case "POST /usf4/next":
                case "POST /usf4/submit":
                case "POST /usf4/fail":
                case "POST /usf4/release":
                case "GET /usf4/status":
                case "GET /usf6/status":
                case "POST /usf6/control":
                    String nonce = h.getOrDefault("x-cb-nonce","");
                    if (s.token == null || now() >= s.tokenDeadline || !same("Bearer " + s.token,h.get("authorization"))
                            || !nonce.matches("[A-Za-z0-9_-]{32}")
                            || (route.endsWith("/ping") && s.pings >= 64)
                            || (!route.endsWith("/revoke") && s.nonces.size() >= (s.coordinator != null ? 4096 : 256))
                            || !s.nonces.add(nonce)) {
                        reply(c,401,"{\"error\":\"unauthorized\"}"); break;
                    }
                    if (route.endsWith("/revoke")) {
                        if (s.trust != null) {
                            try { Files.deleteIfExists(s.trust.toPath()); }
                            catch (IOException e) { reply(c,503,"{\"error\":\"trust_unavailable\"}"); break; }
                        }
                        s.token = null; s.nonces.clear();
                        reply(c,200,"{\"revoked\":true}"); stop();
                    } else if ((route.contains("/usf4/") || route.contains("/usf6/"))) {
                        if (s.coordinator == null) { reply(c,403,"{\"error\":\"downloads_disabled\"}"); break; }
                        UserscriptBatchRegistry.Result result = s.coordinator.handle(route,h);
                        reply(c,result.status,result.body);
                    } else if (route.contains("/usf3/")) {
                        if (s.registry == null) { reply(c,403,"{\"error\":\"batch_disabled\"}"); break; }
                        UserscriptBatchRegistry.Result result = s.registry.handle(route,h);
                        reply(c,result.status,result.body);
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
