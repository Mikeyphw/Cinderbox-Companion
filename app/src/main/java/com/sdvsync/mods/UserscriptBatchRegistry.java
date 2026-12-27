package com.sdvsync.mods;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.stream.Stream;

/**
 * USF03: durable identity-only admission. No downloads, provider tokens, mod or game paths.
 * Batch identity = SHA-256 of the ordered, game-bound manifest; item identity = batch:index.
 */
public final class UserscriptBatchRegistry {
    public static final int MAX_ITEMS = 500, PAGE_SIZE = 20, MAX_BATCHES = 32;
    private static final String GAME = "stardewvalley", VERSION = "cb-usf3";
    private static final String ID_RE = "[0-9a-f]{64}";
    private static final String ITEM_RE = "[1-9][0-9]{0,11}:[1-9][0-9]{0,11}";
    private static final int MAX_BYTES = 16000;
    private final Path root;

    public UserscriptBatchRegistry(File directory) { root = directory.toPath(); }
    public static final class Result {
        public final int status;
        public final String body;
        Result(int status, String body) { this.status = status; this.body = body; }
    }
    public static final class Summary {
        public final int registered, staging;
        public final String latestId, latestState;
        public final int latestReceived, latestTotal;
        Summary(int registered, int staging, Batch latest) {
            this.registered = registered; this.staging = staging;
            latestId = latest == null ? null : latest.id;
            latestState = latest == null ? null : latest.registered ? "REGISTERED" : "STAGING";
            latestReceived = latest == null ? 0 : latest.items.size();
            latestTotal = latest == null ? 0 : latest.total;
        }
    }
    private static final class Refusal extends Exception {
        final int status;
        Refusal(int status) { this.status = status; }
    }
    private static final class Batch {
        final String id;
        final int total;
        final List<String> items;
        boolean registered;
        Batch(String id, int total, boolean registered, List<String> items) {
            this.id = id; this.total = total; this.registered = registered; this.items = items;
        }
    }
    private static void require(boolean valid, int status) throws Refusal {
        if (!valid) throw new Refusal(status);
    }
    private static int number(String value, int max) throws Refusal {
        require(value != null && value.matches("0|[1-9][0-9]{0,2}"),400);
        int n = Integer.parseInt(value);
        require(n <= max,400);
        return n;
    }
    public static String digest(List<String> items) {
        try {
            MessageDigest d = MessageDigest.getInstance("SHA-256");
            d.update((VERSION + "\n" + GAME + "\n").getBytes(StandardCharsets.US_ASCII));
            for (String item : items) d.update((item + "\n").getBytes(StandardCharsets.US_ASCII));
            StringBuilder hex = new StringBuilder();
            for (byte b : d.digest()) hex.append(String.format(Locale.ROOT,"%02x", b & 255));
            return hex.toString();
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    private void ensureRoot() throws IOException {
        if (Files.isSymbolicLink(root)) throw new IOException("unsafe registry");
        Files.createDirectories(root);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) throw new IOException("invalid registry");
    }
    private Path file(String id) { return root.resolve(id + ".batch"); }
    private List<Path> records() throws IOException {
        ensureRoot();
        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.list(root)) {
            Iterator<Path> it = stream.iterator();
            while (it.hasNext()) {
                Path p = it.next();
                if (!p.getFileName().toString().endsWith(".batch")) continue;
                if (!p.getFileName().toString().matches(ID_RE+"\\.batch")
                        || !Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) throw new IOException("invalid record");
                files.add(p);
                if (files.size() > MAX_BATCHES) throw new IOException("registry oversized");
            }
        }
        return files;
    }
    private Batch read(String id) throws IOException {
        Path path = file(id);
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > MAX_BYTES)
            throw new IOException("invalid record");
        List<String> lines = Files.readAllLines(path, StandardCharsets.US_ASCII);
        try {
            require(lines.size() >= 4 && VERSION.equals(lines.get(0)) && id.equals(lines.get(1)),500);
            int total = number(lines.get(2), MAX_ITEMS);
            boolean registered = "REGISTERED".equals(lines.get(3));
            require(registered || "STAGING".equals(lines.get(3)),500);
            List<String> items = new ArrayList<>(lines.subList(4,lines.size()));
            require(total > 0 && items.size() <= total && validItems(items),500);
            require(!registered || (items.size() == total && digest(items).equals(id)),500);
            return new Batch(id,total,registered,items);
        } catch (Refusal | RuntimeException e) { throw new IOException("invalid record"); }
    }
    private static boolean validItems(List<String> items) {
        return items.stream().allMatch(x -> x.matches(ITEM_RE))
                && new HashSet<>(items).size() == items.size();
    }
    private void save(Batch b) throws IOException {
        ensureRoot();
        byte[] content = (VERSION+"\n"+b.id+"\n"+b.total+"\n"+(b.registered?"REGISTERED":"STAGING")
                +"\n"+(b.items.isEmpty()?"":String.join("\n",b.items)+"\n")).getBytes(StandardCharsets.US_ASCII);
        if (content.length > MAX_BYTES) throw new IOException("oversized record");
        Path temp = Files.createTempFile(root,".usf3-", ".tmp");
        try {
            try (FileOutputStream out = new FileOutputStream(temp.toFile())) {
                out.write(content); out.getFD().sync();
            }
            Files.move(temp,file(b.id),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }
    public synchronized List<String> registeredItems(String id) throws IOException {
        if (id == null || !id.matches(ID_RE)) return null;
        ensureRoot();
        Batch batch = read(id);
        return batch != null && batch.registered ? Collections.unmodifiableList(new ArrayList<>(batch.items)) : null;
    }
    public synchronized Summary summary() throws IOException {
        int registered=0, staging=0;
        Batch latest=null; long newest=Long.MIN_VALUE;
        for (Path p : records()) {
            Batch b=read(p.getFileName().toString().substring(0,64));
            if(b==null) continue; // atomic concurrent snapshot, no deletions are provided
            if(b.registered) registered++; else staging++;
            long modified=Files.getLastModifiedTime(p, LinkOption.NOFOLLOW_LINKS).toMillis();
            if(latest==null || modified>newest || (modified==newest && b.id.compareTo(latest.id)>0)) {
                latest=b; newest=modified;
            }
        }
        return new Summary(registered,staging,latest);
    }
    private static Result ack(Batch b, int offset, List<String> page) {
        return new Result(200,"{\"protocol\":\""+VERSION+"\",\"game\":\""+GAME+"\",\"batch\":\""+b.id
                +"\",\"state\":\""+(b.registered?"REGISTERED":"STAGING")+"\",\"total\":"+b.total
                +",\"received\":"+b.items.size()+",\"offset\":"+offset+",\"items\":\""+String.join(",",page)+"\"}");
    }
    /** Caller must first authenticate bearer and fresh nonce, and verify local admission opt-in. */
    public synchronized Result handle(String route, Map<String,String> headers) {
        try {
            String id=headers.get("x-cb-batch");
            require(id!=null && id.matches(ID_RE),400);
            ensureRoot();
            Batch b=read(id);
            if ("POST /usf3/begin".equals(route)) {
                int total=number(headers.get("x-cb-total"),MAX_ITEMS);
                require(total>0,400);
                if(b==null) {
                    require(records().size()<MAX_BATCHES,429);
                    b=new Batch(id,total,false,new ArrayList<>());
                    save(b);
                } else require(b.total==total,409);
                return ack(b,0,Collections.emptyList());
            }
            require(b!=null,404);
            if ("POST /usf3/page".equals(route)) {
                int offset=number(headers.get("x-cb-offset"),MAX_ITEMS);
                String raw=headers.get("x-cb-items");
                require(raw!=null && raw.length()<=520,400);
                List<String> page=Arrays.asList(raw.split(",",-1));
                require(page.size()<=PAGE_SIZE && validItems(page),400);
                require(offset+page.size()<=b.total && offset<=b.items.size(),409);
                if(offset<b.items.size()) {
                    require(offset+page.size()<=b.items.size()
                            && b.items.subList(offset,offset+page.size()).equals(page),409);
                } else {
                    require(!b.registered,409);
                    Set<String> known=new HashSet<>(b.items);
                    require(page.stream().noneMatch(known::contains),409);
                    b.items.addAll(page); save(b);
                }
                return ack(b,offset,page);
            }
            if ("POST /usf3/commit".equals(route)) {
                require(b.items.size()==b.total && digest(b.items).equals(id),409);
                if(!b.registered) { b.registered=true; save(b); }
                return ack(b,0,Collections.emptyList());
            }
            if ("GET /usf3/status".equals(route)) {
                int offset=number(headers.get("x-cb-offset"),MAX_ITEMS);
                require(offset<=b.items.size(),409);
                return ack(b,offset,b.items.subList(offset,Math.min(offset+PAGE_SIZE,b.items.size())));
            }
            return new Result(404,"{\"error\":\"unknown_route\"}");
        } catch (Refusal e) { return new Result(e.status,"{\"error\":\"registration_refused\"}"); }
        catch (IOException | RuntimeException e) { return new Result(503,"{\"error\":\"registry_unavailable\"}"); }
    }
}
