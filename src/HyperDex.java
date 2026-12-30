import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.os.FileObserver;
import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.util.*;

public final class HyperDex {
    static final Path ROOT = Paths.get("/data/adb/odex_index");
    static final String DB = "/data/adb/lspd/config/dex2oat_service.db";
    static final String SELECT = "SELECT odex_path,odex_mtime FROM managed_odex WHERE pkg=? AND apk_path=?";
    static final String WRITE = "INSERT OR REPLACE INTO managed_odex(pkg,apk_path,odex_path,odex_mtime) VALUES(?,?,?,?)";
    static final int CHANGED = FileObserver.MOVED_TO | FileObserver.CLOSE_WRITE | FileObserver.CREATE;
    final List<FileObserver> observers = new ArrayList<>();
    final Handler handler = new Handler(Looper.myLooper());
    final Runnable scan = this::refresh;

    static void log(String message) {
        System.out.printf("%tT %s%n", new Date(), message);
    }

    static String pm(String... args) throws Exception {
        List<String> cmd = new ArrayList<>(Arrays.asList("/system/bin/timeout","15","/system/bin/pm"));
        Collections.addAll(cmd,args);
        ProcessBuilder proc = new ProcessBuilder(cmd).redirectErrorStream(true);
        proc.environment().remove("CLASSPATH");
        Process p = proc.start();
        StringBuilder out = new StringBuilder();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = in.readLine()) != null) {
                if (out.length() < 32768) out.append(line.trim()).append('\n');
            }
        }
        if (p.waitFor()!=0) return "";
        return out.toString();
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
    void watch(File dir, String target) {
        if (!dir.isDirectory()) return;
        FileObserver observer = new FileObserver(dir,CHANGED | FileObserver.MOVE_SELF | FileObserver.DELETE_SELF) {
            @Override public void onEvent(int event, String name) {
                if (name!=null && !target.equals(name)) return;
                handler.removeCallbacks(scan);
                handler.postDelayed(scan,250);
            }
        };
        observers.add(observer);
        observer.startWatching();
    }

    void check(String pkg) throws Exception {
        String first=pm("path",pkg).split("\n",2)[0];
        if (!first.startsWith("package:/data/app/") || !first.endsWith("/base.apk")) return;
        File apk=new File(first.substring(8));
        File dir=apk.getParentFile();
        if (!dir.getName().startsWith(pkg+"-") || !apk.isFile()) return;
        watch(dir,"oat");
        File oat=new File(dir,"oat");
        watch(oat,"arm64");
        File arch=new File(oat,"arm64");
        watch(arch,"base.odex");
        File file=new File(arch,"base.odex");
        long mtime=file.lastModified();
        if (mtime<=0 || file.length()==0 || !new File(arch,"base.vdex").isFile()) {
            log(pkg+" waiting for ART output");
            return;
        }
        String art=pm("art","dump",pkg);
        String main=art.split("known secondary dex files:",2)[0];
        if (!main.contains("path: "+apk+"\n") || !main.contains("[location is "+file+"]")
                || !(main.contains("arm64: [status=speed-profile]") || main.contains("arm64: [status=speed]"))) {
            log(pkg+" skipped: check primary ART status");
            return;
        }
        sync(pkg,apk,file,mtime);
        log(pkg+" checked "+mtime);
    }

    void refresh() {
        for (FileObserver observer:observers) observer.stopWatching();
        observers.clear();
        watch(new File("/data/system"),"packages.list");
        try {
            for (String line: new LinkedHashSet<>(Files.readAllLines(ROOT.resolve("packages.txt")))) {
                String pkg=line.trim();
                if (!pkg.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")) continue;
                try { check(pkg); }
                catch (Exception e) { log(pkg+" "+e); }
            }
        } catch (IOException e) { log(e.toString()); }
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

    void onFailure(String line,long since) {
        try {
            long now=System.currentTimeMillis()/1000;
            ArtFailure event=ArtFailure.parse(line,Math.max(since,now-60),Files.readAllLines(ROOT.resolve("packages.txt")));
            if (event==null) return;
            String pkg=event.pkg;
            log(pkg+" ART wrapper permission denied");
            int result=repair(pkg,event.apk,event.fd);
            log(pkg+" repair exit="+result);
            if (result==0) refresh();
        } catch (Exception e) { log("repair failed: "+e); }
    }

    Process listen() throws IOException {
        long since=System.currentTimeMillis()/1000;
        Process reader=new ProcessBuilder("/system/bin/logcat","-b","crash","--uid=1082",
            "-v","epoch","-T","1","-e","Failed to execute.*dex2oat64.*Permission denied",
            "-s","DEBUG:F").start();
        Thread t=new Thread(() -> {
            try (BufferedReader in=new BufferedReader(new InputStreamReader(reader.getInputStream()))) {
                String line;
                while ((line=in.readLine())!=null) {
                    final String event=line;
                    handler.post(() -> onFailure(event,since));
                }
            } catch (IOException e) { log("crash reader: "+e); }
        },"artd-events");
        t.setDaemon(true);
        t.start();
        return reader;
    }

    void run() {
        recover();
        Process reader=null;
        try { reader=listen(); }
        catch (IOException e) { log("crash listener unavailable: "+e); }
        FileObserver control=new FileObserver(ROOT.toFile(),FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO) {
            @Override public void onEvent(int event,String name) {
                if ("request".equals(name)) {
                    try {
                        if (Files.readAllLines(ROOT.resolve(name)).contains("stop")) {
                            handler.getLooper().quit();
                            return;
                        }
                    } catch (IOException e) { log(e.toString()); }
                } else if (!"packages.txt".equals(name)) return;
                handler.removeCallbacks(scan);
                handler.post(HyperDex.this::recover);
                handler.post(scan);
            }
        };
        control.startWatching();
        log("watch started");
        handler.post(scan);
        Looper.loop();
        control.stopWatching();
        if (reader!=null) reader.destroy();
        log("watch stopped");
    }

    public static void main(String[] args) throws Exception {
        boolean undo="rollback".equals(args[0]);
        try (RandomAccessFile lock=new RandomAccessFile(ROOT.resolve("lock").toFile(),"rw");
             FileLock held=undo?lock.getChannel().lock():lock.getChannel().tryLock()) {
            if (held==null) return;
            if (undo) {
                if (Files.exists(ROOT.resolve("restore-artd"))) throw new IOException("artd restore pending");
                rollback();
            }
            else {
                Looper.prepare();
                new HyperDex(args[1]).run();
            }
        }
        // FileObserver keeps a non-daemon thread alive after the loop quits.
        if (!undo) System.exit(0);
    }
}
