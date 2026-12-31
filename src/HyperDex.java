import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.io.*;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.util.*;

public final class HyperDex {
    static final Path ROOT = Paths.get("/data/adb/odex_index");
    static final String DB = "/data/adb/lspd/config/dex2oat_service.db";
    static final String SELECT = "SELECT odex_path,odex_mtime FROM managed_odex WHERE pkg=? AND apk_path=?";
    static final String WRITE = "INSERT OR REPLACE INTO managed_odex(pkg,apk_path,odex_path,odex_mtime) VALUES(?,?,?,?)";
    static void log(String message) {
        System.out.printf("%tT %s%n", new Date(), message);
    }

    static Process pm(String... args) throws Exception {
        List<String> cmd = new ArrayList<>(Arrays.asList("/system/bin/timeout","15","/system/bin/pm"));
        Collections.addAll(cmd,args);
        ProcessBuilder proc = new ProcessBuilder(cmd).redirectErrorStream(true);
        proc.environment().remove("CLASSPATH");
        return proc.start();
    }

    // Drain unused output without allocating a String for every split APK or secondary dex.
    static void drain(BufferedReader in) throws IOException {
        while (in.skip(8192)>0) {}
    }

    static String firstPath(Process p) throws Exception {
        try (BufferedReader in=new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String first=in.readLine();
            drain(in);
            return p.waitFor()==0 && first!=null ? first.trim() : "";
        }
    }

    static boolean primaryCompiled(Process p, File apk, File file) throws Exception {
        String path="path: "+apk, location="[location is "+file+"]";
        boolean foundPath=false, foundLocation=false, compiled=false;
        try (BufferedReader in=new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            int remaining=32768; // Preserve the previous trimmed-line cutoff.
            String line;
            while (remaining>0 && (line=in.readLine())!=null) {
                line=line.trim();
                remaining-=line.length()+1;
                int secondary=line.indexOf("known secondary dex files:");
                if (secondary<0) foundPath |= line.endsWith(path);
                else line=line.substring(0,secondary);
                foundLocation |= line.contains(location);
                compiled |= line.contains("arm64: [status=speed-profile]") || line.contains("arm64: [status=speed]");
                if (secondary>=0 || (foundPath && foundLocation && compiled)) break;
            }
            drain(in);
            return p.waitFor()==0 && foundPath && foundLocation && compiled;
        }
    }

    static SQLiteDatabase open() {
        SQLiteDatabase db = SQLiteDatabase.openDatabase(DB, null,
            SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING);
        if (db.getVersion()!=1) {
            db.close();
            throw new IllegalStateException("Unsupported LSPosed index version");
        }
        return db;
    }

    // Keep a before-image for each APK path. Never undo a later change by LSPosed.
    static void sync(String pkg, File apk, File oat, long stamp) throws Exception {
        String[] key = {pkg,apk.getPath()};
        try (SQLiteDatabase db = open()) {
            db.beginTransactionNonExclusive();
            try (Cursor row = db.rawQuery(SELECT,key)) {
                String old = "-";
                if (row.moveToFirst()) {
                    if (!oat.getPath().equals(row.getString(0))) return;
                    old = row.getString(1);
                    if (Long.toString(stamp).equals(old)) return;
                    if (old == null) return;
                }
                if (!apk.isFile() || oat.lastModified()!=stamp) return;
                Path journal = ROOT.resolve(apk.getParentFile().getName()+".row");
                if (Files.exists(journal)) {
                    List<String> prev = Files.readAllLines(journal);
                    if (prev.get(1).equals(key[1]) && prev.get(4).equals(old)) old = prev.get(3);
                }
                Path tmp = ROOT.resolve("pending");
                Files.write(tmp,Arrays.asList(pkg,key[1],oat.getPath(),old,Long.toString(stamp)));
                Files.move(tmp,journal,StandardCopyOption.ATOMIC_MOVE);
                db.execSQL(WRITE,new Object[]{pkg,key[1],oat.getPath(),stamp});
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        }
        log(pkg+" indexed "+stamp);
    }

    static void rollback() throws Exception {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(ROOT,"*.row");
             SQLiteDatabase db = open()) {
            for (Path f:files) {
                List<String> v=Files.readAllLines(f);
                String[] where={v.get(0),v.get(1),v.get(2),v.get(4)};
                String match=" WHERE pkg=? AND apk_path=? AND odex_path=? AND odex_mtime=?";
                if (v.get(3).equals("-")) db.execSQL("DELETE FROM managed_odex"+match,where);
                else db.execSQL("UPDATE managed_odex SET odex_mtime=?"+match,
                    new Object[]{Long.parseLong(v.get(3)),where[0],where[1],where[2],where[3]});
                Files.delete(f);
            }
        }
        log("rollback complete");
    }
    void check(String pkg, BufferedWriter watches) throws Exception {
        String first=firstPath(pm("path",pkg));
        if (!first.startsWith("package:/data/app/") || !first.endsWith("/base.apk")) return;
        File apk=new File(first.substring(8));
        File dir=apk.getParentFile();
        if (!dir.getName().startsWith(pkg+"-") || !apk.isFile()) return;
        File arch=new File(dir,"oat/arm64");
        File file=new File(arch,"base.odex");
        long mtime=file.lastModified();
        boolean ready=mtime>0 && file.length()>0 && new File(arch,"base.vdex").isFile();
        // The watcher rechecks this snapshot after installing inotify watches.
        watches.write((ready ? mtime : 0)+" "+dir+"\n");
        if (!ready) {
            log(pkg+" waiting for ART output");
            return;
        }
        if (!primaryCompiled(pm("art","dump",pkg),apk,file)) {
            log(pkg+" skipped: check primary ART status");
            return;
        }
        sync(pkg,apk,file,mtime);
        log(pkg+" checked "+mtime);
    }

    static final String CONFIG="/data/adb/lspd/config/modules_config.db";
    static final String BY_ID="SELECT DISTINCT s.app_pkg_name FROM scope s JOIN modules m ON m.mid=s.mid WHERE s.user_id=0 AND m.enabled=1";
    static final String BY_NAME="SELECT DISTINCT s.app_pkg_name FROM scope s JOIN modules_state m ON m.module_pkg_name=s.module_pkg_name AND m.user_id=s.user_id WHERE s.user_id=0 AND m.enabled=1";
    static final java.util.regex.Pattern PACKAGE=java.util.regex.Pattern.compile(
        "[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+");

    static Set<String> scopedPackages() {
        Set<String> result=new LinkedHashSet<>();
        // Never let Android's default corruption handler delete another service's database.
        try (SQLiteDatabase db=SQLiteDatabase.openDatabase(CONFIG,null,SQLiteDatabase.OPEN_READONLY,
                ignored -> log("LSPosed scope database corrupt"));
             Cursor schema=db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='modules_state'",null);
             Cursor rows=db.rawQuery(schema.moveToFirst()?BY_NAME:BY_ID,null)) {
            while (rows.moveToNext()) {
                String pkg=rows.getString(0);
                if (pkg!=null && PACKAGE.matcher(pkg).matches()) result.add(pkg);
            }
        } catch (android.database.SQLException e) {
            log("scope unavailable, skipping: "+e);
            return Collections.emptySet();
        }
        return result;
    }

    void refresh(boolean scopeOnly) throws IOException {
        Set<String> packages=scopedPackages();
        // This snapshot only suppresses redundant scans. Never authorize a repair from it.
        Path snapshot=ROOT.resolve("last-packages");
        if (scopeOnly && Files.isRegularFile(snapshot) && Files.isRegularFile(ROOT.resolve("watches"))
                && packages.equals(new HashSet<>(Files.readAllLines(snapshot)))) return;
        Path tmp=ROOT.resolve("watches.tmp");
        try (BufferedWriter watches=Files.newBufferedWriter(tmp)) {
            log("checking "+packages.size()+" packages");
            for (String pkg:packages) {
                try { check(pkg,watches); }
                catch (Exception e) { log(pkg+" "+e); }
            }
        }
        Files.move(tmp,ROOT.resolve("watches"),StandardCopyOption.ATOMIC_MOVE);
        Files.write(tmp,packages);
        Files.move(tmp,snapshot,StandardCopyOption.ATOMIC_MOVE);
    }

    final File repairScript;
    HyperDex(String module) { repairScript=new File(module,"repair.sh"); }

    int repair(String... args) throws Exception {
        List<String> cmd=new ArrayList<>(Arrays.asList("/system/bin/sh",repairScript.getPath()));
        Collections.addAll(cmd,args);
        // Binder shell commands cannot pass a private /data/adb log fd to system_server.
        Process child=new ProcessBuilder(cmd).redirectErrorStream(true).start();
        try (BufferedReader output=new BufferedReader(new InputStreamReader(child.getInputStream()))) {
            String line;
            while ((line=output.readLine())!=null) log(line);
        }
        return child.waitFor();
    }

    void recover() {
        if (!Files.exists(ROOT.resolve("restore-artd"))) return;
        try { repair("recover"); }
        catch (Exception e) { log("restore failed: "+e); }
    }

    void onFailure(String line,long since) throws IOException {
        try {
            long now=System.currentTimeMillis()/1000;
            ArtFailure event=ArtFailure.parse(line,Math.max(since,now-60),scopedPackages());
            if (event==null) return;
            String pkg=event.pkg;
            log(pkg+" ART wrapper permission denied");
            int result=repair(pkg,event.apk,event.fd);
            log(pkg+" repair exit="+result);
            if (result!=0) return;
        } catch (Exception e) { log("repair failed: "+e); return; }
        refresh(false);
    }

    public static void main(String[] args) throws Exception {
        if ("rollback".equals(args[0])) {
            // Wait for the native watcher and its current worker to finish.
            try (RandomAccessFile lock=new RandomAccessFile(ROOT.resolve("lock").toFile(),"rw");
                 FileLock held=lock.getChannel().lock()) {
                if (Files.exists(ROOT.resolve("restore-artd"))) throw new IOException("artd restore pending");
                rollback();
            }
            return;
        }
        if ("eligible".equals(args[0])) {
            if (!scopedPackages().contains(args[1])) System.exit(1);
            return;
        }
        HyperDex worker=new HyperDex(args[1]);
        if ("failure".equals(args[0])) {
            worker.onFailure(args[3],Long.parseLong(args[2]));
        } else if ("scan".equals(args[0])) {
            if ("recover".equals(args[2])) worker.recover();
            worker.refresh("scope".equals(args[2]));
        } else throw new IllegalArgumentException(args[0]);
    }
}
