import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.spi.ToolProvider;

/**
 * Captures everything chapter 4 shows. Run from the repository root with JDK 25:
 *
 *   java capture/CaptureGc.java
 *
 * Runs sample/Orders.java in a 64 MB heap with G1's region log on, and records what all 64 regions
 * hold before and after each collection. Then measures pauses against the amount that survives, and
 * three collectors on the same work. Timings differ from run to run, so the output does too. It fails
 * if the regions don't add up to the sizes in the log line, or a run doesn't show what the page says it does.
 */
public class CaptureGc {
    static final String OUT = "out/gc";
    static final Pattern PAUSE = Pattern.compile("^\\[([\\d.]+)s\\].*? GC\\((\\d+)\\) Pause (Young|Full) (.*?) ?(\\d+)M->(\\d+)M\\((\\d+)M\\) ([\\d.]+)ms$");
    static final Pattern REGION = Pattern.compile("GC\\((\\d+)\\) \\| +(\\d+)\\|(0x\\w+), (0x\\w+), (0x\\w+)\\| *(\\d+)%\\| *(\\w+)\\|(CS|C[mr]|  )\\|");
    static final Pattern REMARK = Pattern.compile("^\\[([\\d.]+)s\\].*? Pause Remark (\\d+)M->(\\d+)M");
    static final Pattern MARK = Pattern.compile("^\\[([\\d.]+)s\\].*? GC\\(\\d+\\) Concurrent Mark Cycle( [\\d.]+ms)?$");

    record Table(StringBuilder type, StringBuilder set, StringBuilder fill, double[] mb) {
        Table() { this(new StringBuilder(), new StringBuilder(), new StringBuilder(), new double[1]); }
        Map<String, Object> json() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("type", type.toString()); m.put("set", set.toString()); m.put("fill", fill.toString());
            return m;
        }
        int count(String types) { return (int) type.chars().filter(c -> types.indexOf(c) >= 0).count(); }
    }

    public static void main(String[] a) throws Exception {
        Files.createDirectories(Path.of(OUT));
        if (ToolProvider.findFirst("javac").orElseThrow().run(System.out, System.err, "-d", OUT,
            "sample/Shop.java", "sample/Orders.java", "capture/CpuTime.java") != 0) throw new IllegalStateException("javac failed");

        Map<String, Object> runs = new LinkedHashMap<>();
        runs.put("nothing", scenario("nothing", 8000, 0));
        runs.put("recent", scenario("recent", 14000, 600));
        runs.put("reports", scenario("reports", 8000, 4));
        runs.put("everything", scenario("everything", 20000, 0));

        Map<String, Object> json = new LinkedHashMap<>();
        json.put("jdk", System.getProperty("java.runtime.version"));
        json.put("runs", runs);
        json.put("survivors", survivors());
        json.put("collectors", collectors());
        String s = Json.write(json);
        Files.writeString(Path.of("data/04-garbage-collection.json"), s + "\n");
        Files.writeString(Path.of("site/04-garbage-collection/capture.js"), "window.CAPTURE = " + s + ";\n");
        System.out.println("OK: " + s.length() + " characters\nsurvivors " + json.get("survivors") + "\ncollectors " + json.get("collectors"));
    }

    static Map<String, Object> scenario(String keep, int requests, int window) throws Exception {
        Path log = Path.of(OUT, keep + ".log");
        Files.deleteIfExists(log);
        List<String> out = java("-XX:+UseG1GC", "-Xms64m", "-Xmx64m", "-XX:G1HeapRegionSize=1m",
            "-Xlog:gc,gc+heap+region=trace:file=" + log + "::filecount=0", "-cp", OUT, "Orders", keep, "" + requests, "" + window);
        Map<Integer, List<Table>> tables = new HashMap<>();
        List<Object> pauses = new ArrayList<>(), marks = new ArrayList<>(), remarks = new ArrayList<>();
        Map<String, Integer> kinds = new TreeMap<>();
        double markStart = -1;
        for (String l : Files.readAllLines(log)) {
            Matcher m = REGION.matcher(l);
            if (m.find()) {
                List<Table> ts = tables.computeIfAbsent(Integer.valueOf(m.group(1)), k -> new ArrayList<>());
                if (m.group(2).equals("0")) ts.add(new Table());
                Table t = ts.getLast();
                long used = Long.decode(m.group(4)) - Long.decode(m.group(3));
                String type = m.group(7);
                t.type.append(type.startsWith("H") ? type.equals("HS") ? 'H' : 'h' : type.charAt(0));
                t.set.append(m.group(8).equals("CS") ? '1' : m.group(8).isBlank() ? '0' : '2'); // 2: picked for a later collection
                t.fill.append(Character.forDigit((int) Math.ceil(used * 10.0 / (1 << 20)), 16)); // tenths, rounded up
                t.mb[0] += used / 1048576.0;
                continue;
            }
            m = MARK.matcher(l);
            if (m.find()) {
                if (m.group(2) == null) markStart = Double.parseDouble(m.group(1));
                else { marks.add(List.of(markStart, Double.valueOf(m.group(1)))); markStart = -1; }
                continue;
            }
            m = REMARK.matcher(l);
            if (m.find()) remarks.add(List.of(Double.valueOf(m.group(1)), Integer.valueOf(m.group(2)), Integer.valueOf(m.group(3))));
            m = PAUSE.matcher(l);
            if (!m.find()) continue;
            List<Table> ts = tables.get(Integer.valueOf(m.group(2)));
            if (ts == null || ts.size() != 2 || ts.get(0).type.length() != 64 || ts.get(1).type.length() != 64)
                throw new IllegalStateException(keep + ": expected two region tables for " + l);
            int before = Integer.parseInt(m.group(5)), after = Integer.parseInt(m.group(6));
            if (Math.abs(ts.get(0).mb[0] - before) > 2 || Math.abs(ts.get(1).mb[0] - after) > 2)
                throw new IllegalStateException(keep + ": regions add up to " + ts.get(0).mb[0] + " and " + ts.get(1).mb[0] + " MB but the log says " + l);
            String kind = m.group(3).equals("Full") ? "Full" : m.group(4).replaceAll("^\\((.*?)\\).*", "$1");
            kinds.merge(kind, 1, Integer::sum);
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("at", Double.valueOf(m.group(1)));
            p.put("kind", kind);
            p.put("humongous", m.group(4).contains("Humongous"));
            p.put("failed", m.group(4).contains("Evacuation Failure"));
            p.put("from", before);
            p.put("to", after);
            p.put("ms", Double.valueOf(m.group(8)));
            p.put("before", ts.get(0).json());
            p.put("after", ts.get(1).json());
            p.put("line", l);
            pauses.add(p);
        }
        boolean oom = out.stream().anyMatch(l -> l.contains("OutOfMemoryError"));
        System.out.println(keep + ": " + kinds + (oom ? ", OutOfMemoryError" : ""));
        boolean ok = switch (keep) {
            case "nothing" -> kinds.keySet().equals(Set.of("Normal")) && !oom;
            case "recent" -> kinds.containsKey("Mixed") && kinds.containsKey("Prepare Mixed") && !kinds.containsKey("Full") && !oom;
            case "reports" -> !kinds.containsKey("Full") && !oom;
            default -> kinds.containsKey("Full") && oom;
        };
        if (!ok) throw new IllegalStateException(keep + " did not show what the page describes");
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("pauses", pauses);
        r.put("marks", marks);
        r.put("remarks", remarks);
        r.put("oom", oom);
        return r;
    }

    /** A fixed 128 MB of new objects per collection, with more or less of it still in use. Median pause for each. */
    static List<Object> survivors() throws Exception {
        List<Object> res = new ArrayList<>();
        for (int window : new int[]{0, 200, 400, 800, 1600}) { // one request is about 28 KB
            List<Double> ms = new ArrayList<>(), mb = new ArrayList<>();
            Path log = Path.of(OUT, "survive.log");
            java("-XX:+UseG1GC", "-Xms3g", "-Xmx3g", "-Xmn128m", "-XX:G1HeapRegionSize=1m", "-XX:MaxTenuringThreshold=0",
                "-XX:-G1UseAdaptiveIHOP", "-XX:InitiatingHeapOccupancyPercent=100",
                "-Xlog:gc:file=" + log + "::filecount=0", "-cp", OUT, "Orders", window == 0 ? "nothing" : "recent", "100000", "" + window);
            int prev = 0;
            for (String l : Files.readAllLines(log)) {
                Matcher m = PAUSE.matcher(l);
                if (!m.find() || !m.group(4).startsWith("(Normal)")) continue;
                int to = Integer.parseInt(m.group(6));
                ms.add(Double.valueOf(m.group(8)));
                mb.add((double) to - prev); // everything that survives moves to old, so this is what was copied
                prev = to;
            }
            ms.subList(0, 3).clear(); // warm-up
            mb.subList(0, 3).clear();
            res.add(List.of(median(mb), median(ms), ms.size()));
        }
        return res;
    }

    /** The same work, with about 420 MB in use in a 1.5 GB heap. Each figure is the median of three runs. */
    static Map<String, Object> collectors() throws Exception {
        Map<String, Object> res = new LinkedHashMap<>();
        Pattern pause = Pattern.compile("GC\\(\\d+\\).* Pause .* ([\\d.]+)ms$");
        for (String gc : List.of("Parallel", "G1", "Z")) {
            List<Double> longest = new ArrayList<>(), total = new ArrayList<>(), cpu = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                Path log = Path.of(OUT, gc + ".log");
                List<String> out = java("-XX:+Use" + gc + "GC", "-Xms1536m", "-Xmx1536m", "-Xlog:gc,gc+phases:file=" + log + "::filecount=0",
                    "-cp", OUT, "CpuTime", "recent", "60000", "15000");
                double max = 0, sum = 0;
                for (String l : Files.readAllLines(log)) {
                    Matcher m = pause.matcher(l);
                    if (m.find()) { double d = Double.parseDouble(m.group(1)); max = Math.max(max, d); sum += d; }
                }
                longest.add(max); total.add(sum);
                cpu.add(Double.valueOf(out.stream().filter(l -> l.startsWith("CPU ")).findFirst().orElseThrow().substring(4)));
            }
            res.put(gc, List.of(median(longest), median(total), median(cpu)));
        }
        return res;
    }

    static double median(List<Double> v) {
        List<Double> s = v.stream().sorted().toList();
        return Math.round(s.get(s.size() / 2) * 1000) / 1000.0;
    }

    static List<String> java(String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        List<String> lines = new BufferedReader(new InputStreamReader(p.getInputStream())).lines().toList();
        int rc = p.waitFor();
        if (rc != 0 && lines.stream().noneMatch(l -> l.contains("OutOfMemoryError"))) throw new IllegalStateException("Failed: " + cmd + "\n" + lines);
        return lines;
    }
}
