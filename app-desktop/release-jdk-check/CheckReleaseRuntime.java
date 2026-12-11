import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/**
 * Run by the JDK that packages the desktop app, as a single source file, in two ways.
 *
 * <p>{@code <javaHome>/bin/java CheckReleaseRuntime.java <release-jdk.properties>} checks the packaging JDK itself:
 * it exits 0 when this JVM's java.vendor and java.runtime.version equal the pin's {@code vendor} and
 * {@code runtimeVersion}.
 *
 * <p>{@code <javaHome>/bin/java CheckReleaseRuntime.java <release-jdk.properties> <runtime image folder>} checks the
 * runtime image the installers bundle: it exits 0 when the image's own {@code release} file has a JAVA_VERSION equal
 * to the pin's {@code runtimeVersion} up to its "+" (17.0.20+8 needs "17.0.20", 17.0.4.1+1 needs "17.0.4.1"), so an
 * image left from a JDK of another version, or with no JAVA_VERSION, is refused.
 *
 * <p>Otherwise it prints one plain line to standard error and exits 1, and the packaging stops. A pin value that
 * starts with "PLACEHOLDER:" is not set yet and never matches.
 */
public final class CheckReleaseRuntime {
    private static final String NOT_SET = "PLACEHOLDER:";

    public static void main(String[] args) {
        if (args.length != 1 && args.length != 2) {
            stop("usage: java CheckReleaseRuntime.java <release-jdk.properties> [<runtime image folder>]");
        }
        Properties pin = new Properties();
        try (InputStream in = new FileInputStream(args[0])) {
            pin.load(in);
        } catch (IOException e) {
            stop("cannot read the runtime pin " + args[0] + ": " + e.getMessage());
        }
        String wantVendor = value(pin, "vendor", args[0]);
        String wantVersion = value(pin, "runtimeVersion", args[0]);
        if (args.length == 2) {
            checkImage(new File(args[1]), wantVendor, wantVersion);
            return;
        }
        String vendor = System.getProperty("java.vendor", "");
        String version = System.getProperty("java.runtime.version", "");
        String home = System.getProperty("java.home", "");
        if (!wantVendor.equals(vendor) || !wantVersion.equals(version)) {
            stop("release packaging needs the pinned runtime " + wantVendor + " " + wantVersion
                + ", but the packaging JDK at " + home + " is " + vendor + " " + version
                + ": set ANDVARI_RELEASE_JDK to the pinned JDK's folder for scripts/build-windows.ps1 or"
                + " scripts/build-linux.sh (or run Gradle on that JDK: JAVA_HOME=<dir> and"
                + " -Porg.gradle.java.installations.paths=<dir>)");
        }
    }

    // The image check reads JAVA_VERSION only: jlink writes it from the java.base module it links, so it comes from
    // the image itself. Every other field of the image's release file would be copied from the packaging JDK's own
    // release file, the same folder the JDK check above has already read, and would prove nothing more. The vendor is
    // proven by that JDK check, and the image is made anew whenever the JDK or the pin changes (both are inputs of
    // every jlink and jpackage task in build.gradle.kts).
    private static void checkImage(File image, String wantVendor, String wantRuntimeVersion) {
        int plus = wantRuntimeVersion.indexOf('+');
        String wantVersion = plus >= 0 ? wantRuntimeVersion.substring(0, plus) : wantRuntimeVersion;
        File release = new File(image, "release");
        Map<String, String> fields = new HashMap<>();
        try {
            for (String line : Files.readAllLines(release.toPath(), StandardCharsets.UTF_8)) {
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String v = line.substring(eq + 1).trim();
                if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) v = v.substring(1, v.length() - 1);
                fields.putIfAbsent(line.substring(0, eq).trim(), v);
            }
        } catch (IOException e) {
            stop("the bundled runtime image at " + image + " has no readable release file, so it is not shown to be the"
                + " pinned runtime " + wantVendor + " " + wantRuntimeVersion + ": remove that folder and package again");
        }
        String version = fields.get("JAVA_VERSION");
        if (version == null || version.isEmpty()) {
            stop("the bundled runtime image at " + image + " names no JAVA_VERSION, so it is not shown to be the pinned"
                + " runtime " + wantVendor + " " + wantRuntimeVersion + ": remove that folder and package again");
        }
        if (!wantVersion.equals(version)) {
            stop("the bundled runtime image at " + image + " is Java " + version + ", not " + wantVersion + " of the pinned"
                + " runtime " + wantVendor + " " + wantRuntimeVersion + ": remove that folder and package again");
        }
    }

    private static String value(Properties pin, String key, String path) {
        String v = pin.getProperty(key, "").trim();
        if (v.isEmpty() || v.startsWith(NOT_SET)) {
            stop("the runtime pin " + path + " has no value for " + key + " yet: no installer may be made");
        }
        return v;
    }

    private static void stop(String line) {
        System.err.println(line);
        System.exit(1);
    }
}
