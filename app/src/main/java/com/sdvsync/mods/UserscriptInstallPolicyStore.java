package com.sdvsync.mods;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.stream.Stream;

/** USF05: local consent only; policy data cannot authorize a filesystem transaction. */
public final class UserscriptInstallPolicyStore {
    private static final Object LOCK=new Object();
    private static final String VERSION="cb-usf5", ID="[0-9a-f]{64}";
    private static final int MAX_BYTES=2_000_000, MAX_OVERRIDES=128;
    private static final Set<String> MODES=Collections.unmodifiableSet(new HashSet<>(Arrays.asList("ASK","MERGE_FILES","CLEAN_REPLACE")));
    private static final Set<String> RUN_STATES=Collections.unmodifiableSet(new HashSet<>(Arrays.asList("READY","SUBMITTING","ADMITTED","REVIEW","COMPLETE","BLOCKED","PAUSED","CANCELLED","FAILED")));
    private final UserscriptBatchRegistry registry;
    private final Path runs, policies;

    public UserscriptInstallPolicyStore(File filesDir) {
        this(new UserscriptBatchRegistry(new File(filesDir,"userscript-batches-v1")),
            new File(filesDir,"userscript-batch-runs-v1"),new File(filesDir,"userscript-batch-policies-v1"));
    }
    public UserscriptInstallPolicyStore(UserscriptBatchRegistry registry, File runs, File policies) {
        this.registry=Objects.requireNonNull(registry);this.runs=runs.toPath();this.policies=policies.toPath();
    }
    public static final class Membership {
        public final String batchId, jobId, item;
        public final int index, total;
        private Membership(String batchId,String jobId,String item,int index,int total) {
            this.batchId=batchId;this.jobId=jobId;this.item=item;this.index=index;this.total=total;
        }
        private String key(String digest) {return index+" "+jobId+" "+digest;}
    }
    public enum Edit { DEFAULT_MODE, ARCHIVE_MODE, DEFAULT_CATEGORY, ARCHIVE_CATEGORY, MOD_MODE, CLEAR_MOD_MODES }
    public static final class Snapshot {
        public final Membership membership;
        public final String digest, revision, defaultMode, defaultCategory, archiveMode, archiveCategory;
        public final Map<String,String> modModes;
        private Snapshot(Membership membership,String digest,String revision,String defaultMode,String defaultCategory,
                         String archiveMode,String archiveCategory,Map<String,String> modModes) {
            this.membership=membership;this.digest=digest;this.revision=revision;this.defaultMode=defaultMode;
            this.defaultCategory=defaultCategory;this.archiveMode=archiveMode;this.archiveCategory=archiveCategory;
            this.modModes=Collections.unmodifiableMap(new TreeMap<>(modModes));
        }
        public String effectiveMode() {return archiveMode==null?defaultMode:archiveMode;}
        public String effectiveCategory(){return archiveCategory==null?defaultCategory:archiveCategory;}
        public Snapshot edit(Edit edit,String key,String value) {
            String dm=defaultMode,dc=defaultCategory,am=archiveMode,ac=archiveCategory;
            Map<String,String> mods=new TreeMap<>(modModes);
            switch(edit) {
                case DEFAULT_MODE: requireMode(value);dm=value;am=null;break;
                case ARCHIVE_MODE: if(value!=null) requireMode(value);am=value;break;
                case DEFAULT_CATEGORY: requireCategory(value);dc=value;ac=null;break;
                case ARCHIVE_CATEGORY: if(value!=null) requireCategory(value);ac=value;break;
                case CLEAR_MOD_MODES: mods.clear();break;
                case MOD_MODE:
                    String normalized=modKey(key);
                    if(value==null) mods.remove(normalized);
                    else {requireMode(value);if(value.equals("ASK")) throw new IllegalArgumentException("Use inherit");mods.put(normalized,value);}
                    if(mods.size()>MAX_OVERRIDES) throw new IllegalArgumentException("Too many manifest overrides");
                    break;
            }
            return new Snapshot(membership,digest,revision,dm,dc,am,ac,mods);
        }
    }
    private static final class Archive {
        String mode,category;
        final Map<String,String> mods=new TreeMap<>();
        boolean empty(){return mode==null && category==null && mods.isEmpty();}
    }
    private static final class Record {
        String mode="ASK",category="",revision="absent";
        final Map<String,Archive> archives=new TreeMap<>();
    }
    private static boolean uuid(String value) {
        try {return UUID.fromString(value).toString().equals(value);}catch(RuntimeException e){return false;}
    }
    private static void requireMode(String value){
        if(value==null||!MODES.contains(value))throw new IllegalArgumentException("Invalid replacement mode");
    }
    private static void requireCategory(String category) {
        if(category==null||category.length()>2048)throw new IllegalArgumentException("Invalid category");
        if(category.isEmpty())return;
        String[] segments=category.split("/",-1);
        if(segments.length>48)throw new IllegalArgumentException("Invalid category");
        for(String segment:segments) {
            if(segment.trim().isEmpty()||segment.startsWith(".")||segment.chars().anyMatch(c->c<32||c==127||"\\:|<>?*\"".indexOf(c)>=0))
                throw new IllegalArgumentException("Unsafe category");
        }
    }
    private static String modKey(String key) {
        if(key==null)throw new IllegalArgumentException("Missing manifest ID");
        String normalized=key.toLowerCase(Locale.ROOT);
        if(normalized.trim().isEmpty()||normalized.getBytes(StandardCharsets.UTF_8).length>256||
                normalized.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Invalid manifest ID");
        return normalized;
    }
    private static String encode(String value) {
        return value.isEmpty()?"-":Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }
    private static String decode(String value) {
        if(value.equals("-"))return "";
        String decoded=new String(Base64.getUrlDecoder().decode(value),StandardCharsets.UTF_8);
        if(!encode(decoded).equals(value))throw new IllegalArgumentException("Noncanonical encoding");
        return decoded;
    }
    private static String sha(byte[] data) {
        try {
            StringBuilder result=new StringBuilder();
            for(byte b:MessageDigest.getInstance("SHA-256").digest(data))result.append(String.format(Locale.ROOT,"%02x",b&255));
            return result.toString();
        } catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static void check(boolean valid) throws IOException {if(!valid)throw new IOException("Invalid batch policy or run record");}
    private static boolean directoryExists(Path root) throws IOException {
        if(!Files.exists(root,LinkOption.NOFOLLOW_LINKS))return false;
        check(Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS));return true;
    }
    /** Exact job UUID + exact Nexus pair + committed manifest. Never match on pair alone. */
    public Membership find(String jobId,String modId,String fileId) throws IOException {
        if(!uuid(jobId)||!directoryExists(runs))return null;
        String expected=modId+":"+fileId;
        Membership result=null;
        Set<String> allJobs=new HashSet<>();
        int records=0;
        try(Stream<Path> stream=Files.list(runs)) {
            Iterator<Path> it=stream.iterator();
            while(it.hasNext()) {
                Path path=it.next();String name=path.getFileName().toString();
                if(!name.endsWith(".run"))continue;
                check(++records<=UserscriptBatchRegistry.MAX_BATCHES && name.matches(ID+"\\.run") &&
                    Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) && Files.size(path)<=100000);
                String id=name.substring(0,64);
                List<String> items=registry.registeredItems(id);
                check(items!=null);
                List<String> lines=Files.readAllLines(path,StandardCharsets.US_ASCII);
                check(lines.size()>=3);
                boolean legacy=lines.get(0).equals("cb-usf4"), diagnostic=lines.get(0).equals("cb-usf7");
                int header=legacy?3:4;
                check(lines.size()==items.size()+header && (legacy||diagnostic||lines.get(0).equals("cb-usf6")) && lines.get(1).equals(id));
                try {
                    check(Long.parseLong(lines.get(2))>=0);
                    if(!legacy) {
                        String[] meta=lines.get(3).split(" ",-1);
                        check(meta.length==2 && Long.parseLong(meta[0])>=1 &&
                            Long.parseLong(meta[0])<=9_007_199_254_740_990L && Arrays.asList("0","1").contains(meta[1]));
                    }
                    Set<Integer> ranks=new HashSet<>();
                    for(int i=0;i<items.size();i++) {
                        String[] row=lines.get(i+header).split(" ",-1);
                        check(row.length==(legacy?5:diagnostic?7:6) && row[0].equals(items.get(i)) && RUN_STATES.contains(row[1]));
                        int attempts=Integer.parseInt(row[3]);check(attempts>=0&&attempts<=3&&Long.parseLong(row[4])>=0);
                        if(diagnostic)check(UserscriptDownloadCoordinator.validRunReason(row[1],row[6]));
                        int rank=legacy?i:Integer.parseInt(row[5]);check(rank>=0&&rank<items.size()&&ranks.add(rank));
                        String job=row[2];
                        check(row[1].equals("READY")?job.equals("-"):
                            (uuid(job)||((row[1].equals("BLOCKED")||row[1].equals("CANCELLED"))&&job.equals("-"))));
                        if(!job.equals("-"))check(allJobs.add(job));
                        if(job.equals(jobId)) {
                            check(result==null && row[0].equals(expected));
                            result=new Membership(id,job,row[0],i,items.size());
                        }
                    }
                } catch(RuntimeException e){throw new IOException("Invalid run record",e);}
            }
        }
        return result;
    }
    private void verify(Membership m,String digest) throws IOException {
        check(m!=null&&digest!=null&&digest.matches(ID));
        String[] ids=m.item.split(":");
        Membership actual=find(m.jobId,ids[0],ids[1]);
        check(actual!=null&&actual.batchId.equals(m.batchId)&&actual.index==m.index&&actual.total==m.total);
    }
    private Path file(Membership m){return policies.resolve(m.batchId+".policy");}
    private Record load(Membership m) throws IOException {
        Record record=new Record();
        if(!directoryExists(policies)||!Files.exists(file(m),LinkOption.NOFOLLOW_LINKS))return record;
        check(Files.isRegularFile(file(m),LinkOption.NOFOLLOW_LINKS)&&Files.size(file(m))<=MAX_BYTES);
        byte[] bytes=Files.readAllBytes(file(m));check(bytes.length<=MAX_BYTES);
        record.revision=sha(bytes);
        List<String> lines=Arrays.asList(new String(bytes,StandardCharsets.US_ASCII).split("\n",-1));
        check(lines.size()>=5&&lines.get(0).equals(VERSION)&&lines.get(1).equals(m.batchId)&&lines.get(lines.size()-1).isEmpty());
        try {
            record.mode=lines.get(2);requireMode(record.mode);
            record.category=decode(lines.get(3));requireCategory(record.category);
            for(int i=4;i<lines.size()-1;i++) {
                String[] f=lines.get(i).split(" ",-1);
                check(f.length==6&&(f[0].equals("A")||f[0].equals("M"))&&f[1].matches("0|[1-9][0-9]{0,2}")&&
                    Integer.parseInt(f[1])<m.total&&uuid(f[2])&&f[3].matches(ID));
                String key=f[1]+" "+f[2]+" "+f[3];
                if(f[0].equals("A")) {
                    check(!record.archives.containsKey(key)&&record.archives.size()<m.total);
                    Archive a=new Archive();
                    if(!f[4].equals("~")){requireMode(f[4]);a.mode=f[4];}
                    if(!f[5].equals("~")){a.category=decode(f[5]);requireCategory(a.category);}
                    record.archives.put(key,a);
                } else {
                    Archive a=record.archives.get(key);check(a!=null&&a.mods.size()<MAX_OVERRIDES);
                    String mod=decode(f[4]);check(mod.equals(modKey(mod))&&!a.mods.containsKey(mod));
                    requireMode(f[5]);check(!f[5].equals("ASK"));a.mods.put(mod,f[5]);
                }
            }
            Set<String> archiveIndexes=new HashSet<>();
            for(Map.Entry<String,Archive> e:record.archives.entrySet())
                check(!e.getValue().empty()&&archiveIndexes.add(e.getKey().split(" ")[0]));
        } catch(RuntimeException e){throw new IOException("Invalid batch policy",e);}
        return record;
    }
    private Snapshot snapshot(Membership m,String digest,Record r) {
        Archive a=r.archives.get(m.key(digest));
        return new Snapshot(m,digest,r.revision,r.mode,r.category,a==null?null:a.mode,a==null?null:a.category,
            a==null?Collections.emptyMap():a.mods);
    }
    public Snapshot read(Membership m,String digest) throws IOException {
        synchronized(LOCK){verify(m,digest);return snapshot(m,digest,load(m));}
    }
    /** Compare-and-set policy revision; callers must also hold the exact archive review lock. */
    public Snapshot commit(Snapshot next) throws IOException {
        synchronized(LOCK) {
            Membership m=next.membership;verify(m,next.digest);
            Record r=load(m);check(r.revision.equals(next.revision));
            r.mode=next.defaultMode;r.category=next.defaultCategory;
            // An archive choice is bound to its exact job and SHA-256, not future attempts.
            r.archives.keySet().removeIf(k->k.startsWith(m.index+" ")&&!k.equals(m.key(next.digest)));
            Archive a=new Archive();a.mode=next.archiveMode;a.category=next.archiveCategory;a.mods.putAll(next.modModes);
            if(a.empty())r.archives.remove(m.key(next.digest));else r.archives.put(m.key(next.digest),a);
            check(r.archives.size()<=m.total);
            StringBuilder b=new StringBuilder(VERSION+"\n"+m.batchId+"\n"+r.mode+"\n"+encode(r.category)+"\n");
            for(Map.Entry<String,Archive> entry:r.archives.entrySet()) {
                Archive v=entry.getValue();String key=entry.getKey();
                b.append("A ").append(key).append(' ').append(v.mode==null?"~":v.mode).append(' ')
                    .append(v.category==null?"~":encode(v.category)).append('\n');
                for(Map.Entry<String,String> mod:v.mods.entrySet())b.append("M ").append(key).append(' ')
                    .append(encode(mod.getKey())).append(' ').append(mod.getValue()).append('\n');
            }
            byte[] bytes=b.toString().getBytes(StandardCharsets.US_ASCII);check(bytes.length<=MAX_BYTES);
            Files.createDirectories(policies);check(directoryExists(policies));
            Path temp=Files.createTempFile(policies,".policy-",".tmp");
            try {
                try(FileOutputStream out=new FileOutputStream(temp.toFile())) {out.write(bytes);out.getFD().sync();}
                Files.move(temp,file(m),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } finally {Files.deleteIfExists(temp);}
            r.revision=sha(bytes);return snapshot(m,next.digest,r);
        }
    }
}
