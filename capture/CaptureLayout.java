import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.spi.ToolProvider;

/**
 * Captures everything chapter 3 shows. Run from the repository root with JDK 25:
 *
 *   java capture/CaptureLayout.java
 *
 * Starts Layouts in four JVMs (compact headers on and off, compressed references on and off) and
 * measures every class with up to six fields of five types. It fails if a layout overlaps, is
 * misaligned or depends on the order fields are declared in, or if an object's header does not
 * decode to its known age, hash code and lock state.
 */
public class CaptureLayout {
    static final String OUT = "out/layout", JAR = OUT + "/agent.jar";

    public static void main(String[] a) throws Exception {
        Files.createDirectories(Path.of(OUT));
        tool("javac", "-Xlint:-removal", "-XDignore.symbol.file", "-d", OUT, "sample/Shop.java", "capture/Json.java", "capture/Layouts.java");
        Path mf = Path.of(OUT, "agent.mf");
        Files.writeString(mf, "Premain-Class: Layouts\n");
        tool("jar", "cfm", JAR, mf.toString(), "-C", OUT, "Layouts.class");

        // The four JVMs run one after another, so they don't compete for memory.
        StringJoiner modes = new StringJoiner(",", "{", "}");
        for (boolean compact : new boolean[]{false, true}) for (boolean big : new boolean[]{false, true}) {
            List<String> args = new ArrayList<>(List.of("-XX:+UseG1GC", "-Xmx512m",
                "-XX:" + (compact ? "+" : "-") + "UseCompactObjectHeaders", "-XX:" + (big ? "-" : "+") + "UseCompressedOops",
                "--sun-misc-unsafe-memory-access=allow", "--add-opens=java.base/java.util=ALL-UNNAMED",
                "-javaagent:" + JAR, "-cp", OUT, "Layouts", "" + compact, "" + big));
            if (!compact && !big) args.add("histogram");
            modes.add("\"" + (compact ? "compact" : "default") + (big ? "Big" : "") + "\":" + java(args).getLast());
        }
        Map<String, Object> flags = new LinkedHashMap<>();
        flags.put("compactByDefault", flag("UseCompactObjectHeaders"));
        flags.put("compressedAt31g", flag("UseCompressedOops", "-Xmx31g"));
        flags.put("compressedAt32g", flag("UseCompressedOops", "-Xmx32g"));
        String s = "{\"jdk\":" + Json.write(System.getProperty("java.runtime.version")) + ",\"flags\":" + Json.write(flags) + ",\"modes\":" + modes + "}";
        Files.writeString(Path.of("data/03-memory-layout.json"), s + "\n");
        Files.writeString(Path.of("site/03-memory-layout/capture.js"), "window.CAPTURE = " + s + ";\n");
        System.out.println("OK: " + s.length() + " characters, flags=" + flags);
    }

    static void tool(String name, String... args) {
        if (ToolProvider.findFirst(name).orElseThrow().run(System.out, System.err, args) != 0)
            throw new IllegalStateException(name + " failed");
    }

    static boolean flag(String name, String... opts) throws Exception {
        List<String> args = new ArrayList<>(List.of(opts));
        args.addAll(List.of("-XX:+PrintFlagsFinal", "-version"));
        for (String l : java(args)) {
            String[] p = l.trim().split("\\s+");
            if (p.length > 3 && p[1].equals(name)) return p[3].equals("true");
        }
        throw new IllegalStateException("No flag " + name);
    }

    static List<String> java(List<String> args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        cmd.addAll(args);
        File err = new File(OUT, "stderr.txt");
        Process p = new ProcessBuilder(cmd).redirectError(err).start();
        List<String> lines = new BufferedReader(new InputStreamReader(p.getInputStream())).lines().toList();
        if (p.waitFor() != 0) throw new IllegalStateException("Failed: " + cmd + "\n" + Files.readString(err.toPath()));
        return lines;
    }
}
