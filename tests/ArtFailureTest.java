import java.io.*;
import java.util.List;

public class ArtFailureTest {
    public static void main(String[] args) throws Exception {
        String pkg="com.ss.android.ugc.aweme";
        String apk="/data/app/~~A/"+pkg+"-X/base.apk";
        String line="1798631164.057 12209 12209 F DEBUG   : Abort message: 'Failed to execute "
            +"(/proc/self/fd/512 /apex/com.android.art/bin/dex2oat64 --zip-fd=6 --zip-location="+apk
            +" --oat-fd=7 --oat-location="+apk.replace("base.apk","oat/arm64/base.odex")
            +" --compiler-filter=speed-profile --compilation-reason=cmdline): Permission denied'";
        if (args.length>0) line=new BufferedReader(new InputStreamReader(System.in)).readLine();
        List<String> allowed=List.of(pkg);
        ArtFailure event=ArtFailure.parse(line,0,allowed);
        if (event==null || !event.pkg.equals(pkg) || !event.fd.equals("512")) throw new AssertionError();
        if (ArtFailure.parse(line,0,List.of("com.other.app"))!=null ||
            ArtFailure.parse(line,Long.MAX_VALUE,allowed)!=null) throw new AssertionError();
        for (String denied:List.of(line.replace("base.odex","split.odex"),line.replace("base.apk","other.apk"),
                line.replace("Permission denied","No space left"),line.replace("speed-profile","verify"),
                line.replace("dex2oat64","dex2oat32"))) {
            if (ArtFailure.parse(denied,0,allowed)!=null) throw new AssertionError();
        }
        System.out.println("ART failure filters OK");
    }
}
