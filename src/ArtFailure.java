import java.util.Collection;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ArtFailure {
    final String pkg, apk, fd;
    private ArtFailure(String pkg, Matcher match) {
        this.pkg=pkg;
        apk=match.group(3);
        fd=match.group(2);
    }
    // Only consume ART's crash buffer entries, never replay historical failures.
    static final Pattern FAILURE = Pattern.compile(
        "^\\s*(\\d+)\\.\\d+\\s+\\d+\\s+\\d+\\s+F DEBUG\\s*: Abort message: 'Failed to execute " +
        "\\(/proc/self/fd/(\\d+) /apex/com.android.art/bin/dex2oat64 .*?--zip-location=(/data/app/\\S+/base\\.apk) " +
        ".*?--oat-location=(\\S+) .*?--compiler-filter=speed-profile .*?\\): Permission denied'$");

    static ArtFailure parse(String line, long since, Collection<String> packages) {
        Matcher m=FAILURE.matcher(line);
        if (!m.matches() || Long.parseLong(m.group(1))<since) return null;
        String dir=m.group(3).substring(0,m.group(3).lastIndexOf('/'));
        if (!(dir+"/oat/arm64/base.odex").equals(m.group(4))) return null;
        for (String pkg:packages) {
            if (pkg.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+") &&
                dir.substring(dir.lastIndexOf('/')+1).startsWith(pkg+"-")) return new ArtFailure(pkg,m);
        }
        return null;
    }
}
