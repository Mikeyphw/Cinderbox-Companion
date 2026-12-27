package com.sdvsync.mods;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.function.LongSupplier;

/** USF04: claims one exact registered file at a time, hands fresh NXM to native admission. */
public final class UserscriptDownloadCoordinator {
    public interface Admission {
        // Implementations must enforce provider authorization, exact identity and native queue gates.
        String submit(String jobId, String modId, String fileId, String nxm);
        String inspect(String jobId, String modId, String fileId);
        int activeCount();
        default Observation observe(String batch,int index,String job,String mod,String file) {
            String state=inspect(job,mod,file);
            return new Observation(state,defaultReason(state));
        }
        // Return true only for an exact, eligible native job action dispatch.
        default boolean control(String job, String mod, String file, String action) { return false; }
        // Bounded, non-secret byte counters. Unknown totals are zero.
        default long[] progress(String job, String mod, String file) { return new long[]{0,0}; }
    }
    public enum Reason {
        AWAITING_LINK, RETRY_DELAY, RATE_LIMITED, AUTH_REQUIRED, NO_NXM, ADMISSION_BUSY,
        DUPLICATE, ADMISSION_REFUSED, RESOLVING, QUEUED, TRANSFERRING, VALIDATING,
        INSTALLING, AWAITING_REVIEW, INSTALL_CONFIRMED, COMPLETION_UNVERIFIED,
        DISCARDED, CANCELLED, TRANSFER_FAILED, INTERRUPTED, VERIFY_REQUIRED,
        TRACKING_UNAVAILABLE, IDENTITY_MISMATCH, MISSING_RECEIPT, PAUSED,
        CANCELLED_PENDING, OUTCOME_UNAVAILABLE, UNKNOWN
    }
    public static final class Observation {
        public final String status;
        public final Reason reason;
        public Observation(String status,Reason reason) {
            this.status=Objects.requireNonNull(status);this.reason=Objects.requireNonNull(reason);
        }
    }
    private static Reason defaultReason(String state) {
        switch(state) {
            case "READY": return Reason.AWAITING_LINK;
            case "SUBMITTING": case "ACTIVE": case "ADMITTED": return Reason.RESOLVING;
            case "REVIEW": return Reason.AWAITING_REVIEW;
            case "COMPLETE": return Reason.COMPLETION_UNVERIFIED;
            case "PAUSED": return Reason.PAUSED;
            case "CANCELLED": return Reason.CANCELLED;
            case "FAILED": return Reason.TRANSFER_FAILED;
            case "RATE_LIMITED": return Reason.RATE_LIMITED;
            case "RETRY": return Reason.RETRY_DELAY;
            default: return Reason.UNKNOWN;
        }
    }
    private static boolean validReason(String state,Reason reason) {
        switch(state) {
            case "READY": return Arrays.asList(Reason.AWAITING_LINK,Reason.RETRY_DELAY,Reason.RATE_LIMITED,Reason.ADMISSION_BUSY).contains(reason);
            case "SUBMITTING": case "ADMITTED": return Arrays.asList(Reason.RESOLVING,Reason.QUEUED,Reason.TRANSFERRING,Reason.VALIDATING,Reason.INSTALLING).contains(reason);
            case "REVIEW": return reason==Reason.AWAITING_REVIEW;
            case "COMPLETE": return reason==Reason.INSTALL_CONFIRMED||reason==Reason.COMPLETION_UNVERIFIED;
            case "CANCELLED": return Arrays.asList(Reason.CANCELLED,Reason.DISCARDED,Reason.CANCELLED_PENDING).contains(reason);
            case "FAILED": return reason==Reason.TRANSFER_FAILED||reason==Reason.INTERRUPTED;
            case "PAUSED": return reason==Reason.PAUSED;
            case "BLOCKED": return Arrays.asList(Reason.RETRY_DELAY,Reason.RATE_LIMITED,Reason.AUTH_REQUIRED,Reason.NO_NXM,Reason.ADMISSION_BUSY,Reason.DUPLICATE,Reason.ADMISSION_REFUSED,Reason.VERIFY_REQUIRED,Reason.TRACKING_UNAVAILABLE,Reason.IDENTITY_MISMATCH,Reason.MISSING_RECEIPT,Reason.OUTCOME_UNAVAILABLE,Reason.UNKNOWN).contains(reason);
            default: return false;
        }
    }
    public static boolean validRunReason(String state,String reason) {
        try{return validReason(state,Reason.valueOf(reason));}catch(RuntimeException e){return false;}
    }
    private static final int MAX_ATTEMPTS=3;
    private static final long LEASE_MS=120_000, RATE_MS=30_000;
    private final UserscriptBatchRegistry registry;
    private final Path root;
    private final Admission admission;
    private final LongSupplier clock;
    private final SecureRandom random=new SecureRandom();
    private String batch, claim;
    private int slots, claimed=-1;
    private long leaseUntil;
    private List<String> items;
    private List<Row> rows;
    private long cooldown, revision;
    private boolean paused;
    private static final Set<String> STATES=new HashSet<>(Arrays.asList("READY","SUBMITTING","ADMITTED","REVIEW","COMPLETE","BLOCKED","PAUSED","CANCELLED","FAILED"));
    private static final class Row {
        String state="READY", job="-";
        Reason reason=Reason.AWAITING_LINK;
        int attempts, rank;
        long after;
    }
    public UserscriptDownloadCoordinator(UserscriptBatchRegistry registry, File directory, Admission admission) {
        this(registry,directory,admission,System::currentTimeMillis);
    }
    public UserscriptDownloadCoordinator(UserscriptBatchRegistry registry, File directory, Admission admission, LongSupplier clock) {
        this.registry=Objects.requireNonNull(registry);root=directory.toPath();
        this.admission=Objects.requireNonNull(admission);this.clock=clock;
    }
    private static final class Refused extends Exception {
        final int code; Refused(int code) { this.code=code; }
    }
    private static void need(boolean ok,int code) throws Refused { if(!ok) throw new Refused(code); }
    private static int number(String s,int max) throws Refused {
        need(s!=null && s.matches("0|[1-9][0-9]{0,2}"),400);
        int n=Integer.parseInt(s);need(n<=max,400);return n;
    }
    private static boolean uuid(String s) {
        try { return UUID.fromString(s).toString().equals(s); } catch(RuntimeException e) { return false; }
    }
    private Path path() { return root.resolve(batch+".run"); }
    private void root() throws IOException {
        if(Files.isSymbolicLink(root)) throw new IOException("invalid run directory");
        Files.createDirectories(root);
        if(!Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS)) throw new IOException("invalid run directory");
    }
    private void load() throws IOException {
        root(); rows=new ArrayList<>(); cooldown=0; revision=0; paused=false;
        if(!Files.exists(path(),LinkOption.NOFOLLOW_LINKS)) {
            for(int i=0;i<items.size();i++) { Row r=new Row();r.rank=i;rows.add(r); }
            save();return;
        }
        if(!Files.isRegularFile(path(),LinkOption.NOFOLLOW_LINKS) || Files.size(path())>100000)
            throw new IOException("invalid run");
        List<String> lines=Files.readAllLines(path(),StandardCharsets.US_ASCII);
        try {
            boolean legacy=lines.get(0).equals("cb-usf4"), diagnostic=lines.get(0).equals("cb-usf7");
            int header=legacy?3:4;
            if(lines.size()!=items.size()+header || (!legacy&&!diagnostic&&!lines.get(0).equals("cb-usf6")) || !lines.get(1).equals(batch))
                throw new IOException("invalid run identity");
            cooldown=Long.parseLong(lines.get(2));
            if(cooldown<0) throw new IOException("invalid cooldown");
            if(!legacy) {
                String[] meta=lines.get(3).split(" ",-1);
                if(meta.length!=2 || !Arrays.asList("0","1").contains(meta[1])) throw new IOException("invalid run control");
                revision=Long.parseLong(meta[0]); paused=meta[1].equals("1");
                if(revision<1 || revision>9_007_199_254_740_990L) throw new IOException("invalid revision");
            }
            Set<Integer> ranks=new HashSet<>();Set<String> jobs=new HashSet<>();
            for(int i=0;i<items.size();i++) {
                String[] f=lines.get(i+header).split(" ",-1);
                if(f.length!=(legacy?5:diagnostic?7:6) || !f[0].equals(items.get(i)) || !STATES.contains(f[1])) throw new IOException("invalid row");
                Row r=new Row();r.state=f[1];r.job=f[2];r.attempts=Integer.parseInt(f[3]);r.after=Long.parseLong(f[4]);r.rank=legacy?i:Integer.parseInt(f[5]);
                r.reason=diagnostic?Reason.valueOf(f[6]):(r.state.equals("CANCELLED")&&r.job.equals("-")?Reason.CANCELLED_PENDING:defaultReason(r.state));
                if(!validReason(r.state,r.reason))throw new IOException("invalid reason");
                if(r.rank<0||r.rank>=items.size()||!ranks.add(r.rank)) throw new IOException("invalid rank");
                if(r.attempts<0 || r.attempts>MAX_ATTEMPTS || r.after<0 ||
                    (r.state.equals("READY") ? !r.job.equals("-") : !(uuid(r.job) || ((r.state.equals("BLOCKED")||r.state.equals("CANCELLED")) && r.job.equals("-")))))
                    throw new IOException("invalid row");
                if(!r.job.equals("-")&&!jobs.add(r.job))throw new IOException("duplicate job");
                rows.add(r);
            }
        } catch(RuntimeException e) { throw new IOException("invalid run",e); }
    }
    private void save() throws IOException {
        if(revision>=9_007_199_254_740_990L) throw new IOException("revision exhausted");
        revision++;
        StringBuilder b=new StringBuilder("cb-usf7\n").append(batch).append('\n').append(cooldown).append('\n')
            .append(revision).append(' ').append(paused?"1":"0").append('\n');
        for(int i=0;i<rows.size();i++) {
            Row r=rows.get(i);
            b.append(items.get(i)).append(' ').append(r.state).append(' ').append(r.job).append(' ')
                .append(r.attempts).append(' ').append(r.after).append(' ').append(r.rank).append(' ').append(r.reason.name()).append('\n');
        }
        Path temp=Files.createTempFile(root,".run-",".tmp");
        try {
            try(FileOutputStream out=new FileOutputStream(temp.toFile())) {
                out.write(b.toString().getBytes(StandardCharsets.US_ASCII));out.getFD().sync();
            }
            Files.move(temp,path(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }
    private void clearClaim() { claimed=-1;claim=null;leaseUntil=0; }
    private void retry(Row r,long delay,Reason reason) {
        r.job="-";r.reason=reason;
        if(r.attempts>=MAX_ATTEMPTS) r.state="BLOCKED";
        else {r.state="READY";r.after=clock.getAsLong()+delay;}
    }
    private void rate(Row r) {
        retry(r,RATE_MS,Reason.RATE_LIMITED);cooldown=Math.max(cooldown,clock.getAsLong()+RATE_MS);
    }
    private Observation observe(int index,Row row) {
        String[] ids=items.get(index).split(":");
        return admission.observe(batch,index,row.job,ids[0],ids[1]);
    }
    private void reconcile() throws IOException {
        boolean changed=false;
        for(int i=0;i<rows.size();i++) {
            Row r=rows.get(i);
            if(r.job.equals("-")) continue;
            // Confirmed historical outcomes remain durable even if the normal journal is pruned.
            if(r.state.equals("COMPLETE")&&r.reason==Reason.INSTALL_CONFIRMED)continue;
            if(r.state.equals("CANCELLED")&&r.reason==Reason.DISCARDED)continue;
            String previous=r.state;Reason previousReason=r.reason;
            Observation observation=observe(i,r);
            String status=observation.status;
            // Old complete/cancelled rows may have an unqualified legacy origin. Only
            // refine with a matching terminal observation; never invent an installed result.
            if(previous.equals("COMPLETE")||previous.equals("CANCELLED")) {
                if(status.equals(previous)&&validReason(previous,observation.reason))r.reason=observation.reason;
            } else switch(status) {
                case "ACTIVE":
                    r.state=previous.equals("REVIEW")?"BLOCKED":"ADMITTED";
                    r.reason=r.state.equals("BLOCKED")?Reason.VERIFY_REQUIRED:observation.reason;break;
                case "RATE_LIMITED": case "RETRY":
                    if(previous.equals("SUBMITTING")||previous.equals("ADMITTED")) {
                        if(status.equals("RATE_LIMITED"))rate(r);else retry(r,3000,Reason.RETRY_DELAY);
                        changed=true;
                    } else {r.state="BLOCKED";r.reason=observation.reason;}
                    break;
                case "REVIEW": case "COMPLETE": case "PAUSED": case "CANCELLED": case "FAILED":
                    r.state=status;r.reason=observation.reason;break;
                default: r.state="BLOCKED";r.reason=observation.reason;
            }
            if(!validReason(r.state,r.reason)){r.state="BLOCKED";r.reason=Reason.UNKNOWN;}
            if(!previous.equals(r.state)||previousReason!=r.reason) changed=true;
        }
        if(changed)save();
    }
    private boolean retryable(Row row) {
        if(!Arrays.asList("BLOCKED","FAILED","CANCELLED").contains(row.state))return false;
        if(row.job.equals("-"))return true;
        return Arrays.asList(Reason.TRANSFER_FAILED,Reason.INTERRUPTED,Reason.CANCELLED,Reason.DISCARDED,
            Reason.RETRY_DELAY,Reason.RATE_LIMITED,Reason.AUTH_REQUIRED).contains(row.reason);
    }
    private UserscriptBatchRegistry.Result reply(String state,int index,long wait) {
        int active=0, complete=0, review=0, blocked=0, cancelled=0, held=0;
        for(Row row:rows) switch(row.state) {
            case "SUBMITTING": case "ADMITTED": active++;break;
            case "COMPLETE": complete++;break;
            case "REVIEW": review++;break;
            case "BLOCKED": case "FAILED": blocked++;break;
            case "CANCELLED": cancelled++;break;
            case "PAUSED": held++;break;
        }
        return new UserscriptBatchRegistry.Result(200,"{\"protocol\":\"cb-usf4\",\"batch\":\""+batch
            +"\",\"state\":\""+state+"\",\"index\":"+index+",\"item\":\""+(index<0?"":items.get(index))
            +"\",\"claim\":\""+(state.equals("CLAIM")?claim:"")+"\",\"wait_ms\":"+wait
            +",\"total\":"+items.size()+",\"active\":"+active+",\"complete\":"+complete
            +",\"review\":"+review+",\"blocked\":"+blocked+",\"cancelled\":"+cancelled+",\"held\":"+held+"}");
    }
    private void validateClaim(Map<String,String> h) throws Refused {
        need(!paused && claimed>=0 && rows.get(claimed).state.equals("READY") && clock.getAsLong()<leaseUntil && claim.equals(h.get("x-cb-claim"))
            && Integer.toString(claimed).equals(h.get("x-cb-index")),409);
    }
    private static String link(Map<String,String> h) throws Refused {
        String a=h.get("x-cb-link-a"),b=h.getOrDefault("x-cb-link-b",""),c=h.getOrDefault("x-cb-link-c","");
        need(a!=null && !a.isEmpty() && a.length()<=700 && b.length()<=700 && c.length()<=700,400);
        String raw=a+b+c;
        need(raw.length()<=2048 && raw.startsWith("nxm://") && raw.matches("[!-~]+"),400);
        return raw;
    }
    private UserscriptBatchRegistry.Result management(int offset,boolean requested) throws Refused {
        need(offset>=0&&offset<rows.size(),400);
        Map<String,Integer> counts=new TreeMap<>();
        for(String state:STATES)counts.put(state,0);
        int installed=0,discarded=0,unverified=0;
        for(Row row:rows) {
            counts.put(row.state,counts.get(row.state)+1);
            if(row.reason==Reason.INSTALL_CONFIRMED)installed++;
            if(row.reason==Reason.DISCARDED)discarded++;
            if(row.reason==Reason.COMPLETION_UNVERIFIED)unverified++;
        }
        StringJoiner countJson=new StringJoiner(",","{","}");
        for(Map.Entry<String,Integer> e:counts.entrySet())countJson.add("\""+e.getKey()+"\":"+e.getValue());
        StringBuilder b=new StringBuilder("{\"protocol\":\"cb-usf6\",\"batch\":\"").append(batch)
            .append("\",\"revision\":").append(revision).append(",\"paused\":").append(paused)
            .append(",\"total\":").append(items.size()).append(",\"offset\":").append(offset)
            .append(",\"requested\":").append(requested).append(",\"counts\":").append(countJson)
            .append(",\"diagnostic_version\":1,\"installed\":").append(installed)
            .append(",\"discarded\":").append(discarded).append(",\"unverified\":").append(unverified).append(",\"rows\":[");
        for(int i=offset;i<Math.min(offset+20,rows.size());i++) {
            Row r=rows.get(i);String[] ids=items.get(i).split(":");
            long[] bytes=r.job.equals("-")?new long[]{0,0}:admission.progress(r.job,ids[0],ids[1]);
            long received=bytes!=null&&bytes.length==2?Math.max(0,Math.min(bytes[0],9_007_199_254_740_991L)):0;
            long total=bytes!=null&&bytes.length==2?Math.max(0,Math.min(bytes[1],9_007_199_254_740_991L)):0;
            if(i>offset)b.append(',');
            b.append("{\"index\":").append(i).append(",\"item\":\"").append(items.get(i))
              .append("\",\"state\":\"").append(r.state).append("\",\"rank\":").append(r.rank)
              .append(",\"attempts\":").append(r.attempts).append(",\"received\":").append(received)
              .append(",\"bytes\":").append(total).append(",\"reason\":\"").append(r.reason.name())
              .append("\",\"retryable\":").append(retryable(r)).append('}');
        }
        return new UserscriptBatchRegistry.Result(200,b.append("]}").toString());
    }
    private UserscriptBatchRegistry.Result manage(Map<String,String> h) throws Refused,IOException {
        need(Long.toString(revision).equals(h.get("x-cb-revision")),409);
        String action=h.get("x-cb-action");
        need(action!=null,400);
        int offset=number(h.get("x-cb-offset"),499);need(offset<rows.size(),400);
        boolean requested=false;
        if(action.equals("PAUSE_BATCH")||action.equals("RESUME_BATCH")) {
            paused=action.equals("PAUSE_BATCH");clearClaim();save();
        } else if(action.equals("CANCEL_PENDING")) {
            // Only not-yet-allocated rows are cancelled; never touch another batch or a review.
            for(Row r:rows) if(r.job.equals("-")&&(r.state.equals("READY")||r.state.equals("BLOCKED"))){r.state="CANCELLED";r.reason=Reason.CANCELLED_PENDING;}
            clearClaim();save();
        } else {
            int i=number(h.get("x-cb-index"),499);need(i<rows.size(),400);
            Row r=rows.get(i);String[] ids=items.get(i).split(":");
            if(action.equals("UP")||action.equals("DOWN")) {
                need(r.state.equals("READY"),409);
                int best=-1;
                for(int j=0;j<rows.size();j++) {
                    Row candidate=rows.get(j);
                    if(!candidate.state.equals("READY"))continue;
                    if(action.equals("UP")&&candidate.rank<r.rank&&(best<0||candidate.rank>rows.get(best).rank))best=j;
                    if(action.equals("DOWN")&&candidate.rank>r.rank&&(best<0||candidate.rank<rows.get(best).rank))best=j;
                }
                need(best>=0,409);int old=r.rank;r.rank=rows.get(best).rank;rows.get(best).rank=old;
                clearClaim();save();
            } else if(action.equals("RETRY")) {
                need(retryable(r),409);
                if(!r.job.equals("-")) {
                    String status=observe(i,r).status;
                    need(Arrays.asList("FAILED","CANCELLED","RETRY","RATE_LIMITED","REAUTH_REQUIRED").contains(status),409);
                    if(status.equals("RATE_LIMITED"))cooldown=Math.max(cooldown,clock.getAsLong()+RATE_MS);
                }
                r.state="READY";r.reason=Reason.AWAITING_LINK;r.job="-";r.attempts=0;r.after=0;clearClaim();save();
            } else if(action.equals("CANCEL")&&r.job.equals("-")) {
                need(r.state.equals("READY")||r.state.equals("BLOCKED"),409);
                r.state="CANCELLED";r.reason=Reason.CANCELLED_PENDING;clearClaim();save();
            } else {
                need(!r.job.equals("-"),409);
                need((action.equals("PAUSE")&&r.state.equals("ADMITTED"))||
                    (action.equals("RESUME")&&r.state.equals("PAUSED"))||
                    (action.equals("CANCEL")&&(r.state.equals("ADMITTED")||r.state.equals("PAUSED"))),409);
                // Native dispatch is not a successful transfer control outcome.
                need(admission.control(r.job,ids[0],ids[1],action),409);
                requested=true;clearClaim();save();
            }
        }
        return management(offset,requested);
    }
    /** Local app control uses the same serialized state and revision checks as the browser. */
    public synchronized UserscriptBatchRegistry.Result localStatus(int offset) {
        if(batch==null)return new UserscriptBatchRegistry.Result(409,"{}");
        Map<String,String> h=new HashMap<>();h.put("x-cb-batch",batch);h.put("x-cb-offset",Integer.toString(offset));
        return handle("GET /usf6/status",h);
    }
    public synchronized UserscriptBatchRegistry.Result localControl(String id,String expected,String action,int index,int offset) {
        Map<String,String> h=new HashMap<>();h.put("x-cb-batch",id);h.put("x-cb-revision",expected);h.put("x-cb-action",action);
        h.put("x-cb-index",Integer.toString(index));h.put("x-cb-offset",Integer.toString(offset));
        return handle("POST /usf6/control",h);
    }
    public synchronized UserscriptBatchRegistry.Result handle(String route, Map<String,String> h) {
        try {
            String id=h.get("x-cb-batch");
            need(id!=null && id.matches("[0-9a-f]{64}"),400);
            if(route.equals("POST /usf4/start")) {
                int wanted=number(h.get("x-cb-slots"),4);need(wanted>=1,400);
                if(batch==null) {
                    List<String> list=registry.registeredItems(id);need(list!=null,409);
                    batch=id;items=list;slots=wanted;
                    try { load(); } catch(IOException|RuntimeException e) {batch=null;rows=null;items=null;throw e;}
                } else need(batch.equals(id) && slots==wanted,409);
                reconcile();return reply("READY",-1,0);
            }
            need(batch!=null && batch.equals(id),409);
            if(route.equals("GET /usf6/status")) {
                reconcile();return management(number(h.get("x-cb-offset"),499),false);
            }
            if(route.equals("POST /usf6/control")) {
                reconcile();return manage(h);
            }
            if(route.equals("POST /usf4/next")) {
                reconcile();
                if(paused) return reply("WAIT",-1,5000);
                if(rows.stream().anyMatch(r->r.state.equals("BLOCKED")||r.state.equals("FAILED"))) return reply("BLOCKED",-1,0);
                if(rows.stream().allMatch(r->r.state.equals("COMPLETE")||r.state.equals("REVIEW")||r.state.equals("CANCELLED"))) return reply("DONE",-1,0);
                long now=clock.getAsLong();
                if(claimed>=0) {
                    if(now<leaseUntil) return reply("WAIT",-1,Math.min(5000,leaseUntil-now));
                    clearClaim();
                }
                if(now<cooldown) return reply("WAIT",-1,Math.min(RATE_MS,cooldown-now));
                long active=rows.stream().filter(r->r.state.equals("ADMITTED")||r.state.equals("SUBMITTING")).count();
                if(active>=slots || admission.activeCount()>=slots) return reply("WAIT",-1,5000);
                List<Integer> order=new ArrayList<>();
                for(int i=0;i<rows.size();i++) order.add(i);
                order.sort(Comparator.comparingInt(i->rows.get(i).rank));
                for(int i:order) {
                    Row r=rows.get(i);
                    if(!r.state.equals("READY")) continue;
                    if(now<r.after) return reply("WAIT",-1,Math.min(RATE_MS,r.after-now));
                    if(r.attempts>=MAX_ATTEMPTS) {r.state="BLOCKED";r.reason=Reason.RETRY_DELAY;save();return reply("BLOCKED",-1,0);}
                    byte[] bytes=new byte[24];random.nextBytes(bytes);
                    claim=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
                    claimed=i;leaseUntil=now+LEASE_MS;
                    return reply("CLAIM",i,0);
                }
                return reply("WAIT",-1,5000);
            }
            if(route.equals("POST /usf4/release")) {
                // Stop before allocation: release precisely this live claim without consuming an attempt.
                validateClaim(h);clearClaim();return reply("READY",-1,0);
            }
            if(route.equals("POST /usf4/fail")) {
                validateClaim(h);
                String reason=h.get("x-cb-reason");need(Arrays.asList("RATE_LIMITED","RETRY","AUTH_REQUIRED","NO_NXM").contains(reason),400);
                Row r=rows.get(claimed);r.attempts++;
                if(reason.equals("RATE_LIMITED")) rate(r);
                else if(reason.equals("RETRY")) retry(r,3000,Reason.RETRY_DELAY);
                else {r.state="BLOCKED";r.reason=Reason.valueOf(reason);}
                clearClaim();save();return reply("READY",-1,0);
            }
            if(route.equals("POST /usf4/submit")) {
                validateClaim(h);String nxm=link(h);
                int i=claimed;Row r=rows.get(i);String[] ids=items.get(i).split(":");
                // Native admission may have changed since the claim. Refuse before allocation.
                if(admission.activeCount()>=slots) {clearClaim();return reply("WAIT",-1,5000);}
                r.attempts++;r.state="SUBMITTING";r.reason=Reason.RESOLVING;r.job=UUID.randomUUID().toString();
                save();clearClaim(); // durable correlation before credential handoff
                String result=admission.submit(r.job,ids[0],ids[1],nxm);
                switch(result) {
                    case "ACCEPTED": r.state="ADMITTED";r.reason=Reason.RESOLVING;break;
                    case "BUSY": retry(r,5000,Reason.ADMISSION_BUSY);break;
                    case "INVALID": retry(r,3000,Reason.RETRY_DELAY);break;
                    default: r.state="BLOCKED";r.reason=result.equals("DUPLICATE")?Reason.DUPLICATE:Reason.ADMISSION_REFUSED; // no unsafe retry
                }
                save();return reply("READY",-1,0);
            }
            if(route.equals("GET /usf4/status")) {reconcile();return reply("READY",-1,0);}
            return new UserscriptBatchRegistry.Result(404,"{\"error\":\"unknown_route\"}");
        } catch(Refused e) {return new UserscriptBatchRegistry.Result(e.code,"{\"error\":\"orchestration_refused\"}");}
        catch(IOException|RuntimeException e) {
            // Never continue with an unpersisted in-memory run after an I/O or adapter failure.
            batch=null;items=null;rows=null;clearClaim();
            return new UserscriptBatchRegistry.Result(503,"{\"error\":\"orchestration_unavailable\"}");
        }
    }
}
