import java.io.*;
import java.nio.file.*;

// Run with the Android SDK android.jar on the classpath. No Android methods are invoked.
public class PmOutputTest {
    static final File apk=new File("/data/app/~~A/com.test-X/base.apk");
    static final File oat=new File(apk.getParentFile(),"oat/arm64/base.odex");
    static final String path="path: "+apk+"\n";
    static final String location="[location is "+oat+"]\n";
    static final String status="arm64: [status=speed-profile]\n";
    static final String secondary="known secondary dex files:\n";
    static Path input;

    static Process output(String text, int code) throws Exception {
        Files.writeString(input,text);
        return new ProcessBuilder("sh","-c","cat; exit "+code).redirectInput(input.toFile()).start();
    }

    static void check(String text, int code, boolean expected) throws Exception {
        if (HyperDex.primaryCompiled(output(text,code),apk,oat)!=expected)
            throw new AssertionError(text.substring(0,Math.min(text.length(),100)));
    }

    public static void main(String[] args) throws Exception {
        input=Files.createTempFile("pm-output", ".txt");
        try {
            String many="  package:split.apk\n".repeat(20000);
            String paths="  package:"+apk+"  \n"+many;
            if (!HyperDex.firstPath(output(paths,0)).equals("package:"+apk) ||
                !HyperDex.firstPath(output(paths,1)).isEmpty() ||
                !HyperDex.firstPath(output("",0)).isEmpty()) throw new AssertionError();
            String valid=path+status+location;
            check(valid+secondary+many,0,true);
            check(valid+many,1,false);
            check(valid.replace("speed-profile","speed"),0,true);
            check(valid.replace("speed-profile","verify"),0,false);
            check(path+status+secondary+location+many,0,false);
            check(path+location+secondary+status,0,false);
            check(valid.replace("base.apk","base.apk.tmp"),0,false);
            check("x".repeat(32767)+"\n"+valid,0,false);
            check("",0,false);
            System.out.println("pm output checks OK");
        } finally {
            Files.deleteIfExists(input);
        }
    }
}
