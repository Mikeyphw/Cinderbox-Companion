package com.sdvsync.mods;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Retains exact terminal journal observations before bounded history drops them.
 * One slot per registered batch index; an earlier attempt never authorizes a later job.
 * No archive contents, paths, provider credentials or mutable installed-inventory claims.
 */
public final class UserscriptOutcomeStore {
    private static final Object LOCK=new Object();
    private static final Set<String> TERMINAL=Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
        "INSTALLED","COMPLETED","DISCARDED","CANCELLED","FAILED","INTERRUPTED")));
    private final UserscriptInstallPolicyStore membership;
    private final Path root;
    public UserscriptOutcomeStore(File filesDir) {
        this(new UserscriptInstallPolicyStore(filesDir),new File(filesDir,"userscript-batch-outcomes-v1"));
    }
    public UserscriptOutcomeStore(UserscriptInstallPolicyStore membership,File root) {
        this.membership=Objects.requireNonNull(membership);this.root=root.toPath();
    }
    public static boolean isTerminal(String status){return TERMINAL.contains(status);}
    private static boolean uuid(String job) {
        try{return UUID.fromString(job).toString().equals(job);}catch(RuntimeException e){return false;}
    }
    private static void require(boolean condition) throws IOException {
        if(!condition)throw new IOException("Invalid batch outcome record");
    }
    private Path path(String batch,int index) throws IOException {
        require(batch!=null&&batch.matches("[0-9a-f]{64}")&&index>=0&&index<UserscriptBatchRegistry.MAX_ITEMS);
        Path directory=root.resolve(batch);
        require(!Files.exists(root,LinkOption.NOFOLLOW_LINKS)||Files.isDirectory(root,LinkOption.NOFOLLOW_LINKS));
        require(!Files.exists(directory,LinkOption.NOFOLLOW_LINKS)||Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS));
        return directory.resolve(index+".outcome");
    }
    private static String[] read(Path path) throws IOException {
        if(!Files.exists(path,LinkOption.NOFOLLOW_LINKS))return null;
        require(Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&Files.size(path)<=512);
        String[] fields=new String(Files.readAllBytes(path),StandardCharsets.US_ASCII).split("\n",-1);
        require(fields.length==8&&fields[0].equals("cb-usf7-outcome")&&fields[1].matches("[0-9a-f]{64}")&&
            fields[2].matches("0|[1-9][0-9]{0,2}")&&Integer.parseInt(fields[2])<UserscriptBatchRegistry.MAX_ITEMS&&
            uuid(fields[3])&&fields[4].matches("[1-9][0-9]{0,11}:[1-9][0-9]{0,11}")&&TERMINAL.contains(fields[5])&&
            fields[6].matches("0|[1-9][0-9]{0,18}")&&fields[7].isEmpty());
        try{require(Long.parseLong(fields[6])>=0);}catch(NumberFormatException e){throw new IOException("Invalid outcome timestamp",e);}
        return fields;
    }
    /** Called for previously durably recorded terminal journal rows before removal. */
    public boolean remember(String job,String mod,String file,String status,long updatedAt) throws IOException {
        require(TERMINAL.contains(status)&&updatedAt>=0);
        synchronized(LOCK) {
            UserscriptInstallPolicyStore.Membership m=membership.find(job,mod,file);
            if(m==null)return false;
            Path path=path(m.batchId,m.index);
            String[] previous=read(path);
            if(previous!=null) {
                require(previous[1].equals(m.batchId)&&previous[2].equals(Integer.toString(m.index))&&previous[4].equals(m.item));
                if(previous[3].equals(job)) {
                    require(previous[5].equals(status));return true;
                }
            }
            Files.createDirectories(path.getParent());path(m.batchId,m.index);
            byte[] data=("cb-usf7-outcome\n"+m.batchId+"\n"+m.index+"\n"+job+"\n"+m.item+"\n"+status+"\n"+updatedAt+"\n").getBytes(StandardCharsets.US_ASCII);
            Path temp=Files.createTempFile(path.getParent(),".outcome-",".tmp");
            try {
                try(FileOutputStream out=new FileOutputStream(temp.toFile())){out.write(data);out.getFD().sync();}
                Files.move(temp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } finally {Files.deleteIfExists(temp);}
            return true;
        }
    }
    /** The coordinator already validated batch/index/job/pair against the committed run. */
    public String lookup(String batch,int index,String job,String mod,String file) throws IOException {
        require(uuid(job)&&(mod+":"+file).matches("[1-9][0-9]{0,11}:[1-9][0-9]{0,11}"));
        synchronized(LOCK) {
            String[] fields=read(path(batch,index));
            if(fields==null)return null;
            require(fields[1].equals(batch)&&fields[2].equals(Integer.toString(index))&&fields[4].equals(mod+":"+file));
            return fields[3].equals(job)?fields[5]:null;
        }
    }
}
