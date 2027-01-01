import java.lang.classfile.ClassFile;
import java.lang.constant.*;
import java.lang.instrument.Instrumentation;
import java.lang.management.*;
import java.lang.reflect.*;
import java.util.*;

/**
 * Runs inside the JVM being measured; CaptureLayout.java starts it once per set of flags.
 * Sizes come from Instrumentation.getObjectSize, offsets and raw bytes from Unsafe.
 */
public class Layouts {
    static Instrumentation inst;
    static final sun.misc.Unsafe U = unsafe();
    static final String TYPES = "bcilr"; // boolean, char, int, long, reference
    static final ClassDesc[] DESC = {ConstantDescs.CD_boolean, ConstantDescs.CD_char, ConstantDescs.CD_int, ConstantDescs.CD_long, ConstantDescs.CD_String};
    static final int MAX = 6;

    public static void premain(String args, Instrumentation i) { inst = i; }

    static sun.misc.Unsafe unsafe() {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return (sun.misc.Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
    }

    static class Loader extends ClassLoader {
        Class<?> define(String n, byte[] b) { return defineClass(n, b, 0, b.length); }
    }

    public static void main(String[] args) throws Exception {
        boolean compact = Boolean.parseBoolean(args[0]);
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("layouts", layouts(compact ? 8 : 12, args[1].equals("true") ? 8 : 4));
        o.put("header", header(compact));
        o.put("sizes", sizes());
        o.put("pairs", pairs());
        if (args.length > 2) o.put("histogram", histogram());
        System.out.println(Json.write(o));
    }

    // ---- every class with up to six fields

    static Map<String, Object> layouts(int header, int ref) throws Exception {
        Map<String, Object> out = new LinkedHashMap<>();
        Loader cl = new Loader();
        int[] n = new int[5];
        for (n[0] = 0; n[0] <= MAX; n[0]++) for (n[1] = 0; n[1] <= MAX; n[1]++) for (n[2] = 0; n[2] <= MAX; n[2]++)
            for (n[3] = 0; n[3] <= MAX; n[3]++) for (n[4] = 0; n[4] <= MAX; n[4]++) {
                if (Arrays.stream(n).sum() > MAX) continue;
                String key = "" + n[0] + n[1] + n[2] + n[3] + n[4];
                String a = measure(cl, "A" + key, n, false), b = measure(cl, "B" + key, n, true);
                if (!a.equals(b)) throw new IllegalStateException(key + ": layout depends on field order: " + a + " / " + b);
                check(key, a, n, header, ref);
                out.put(key, a);
            }
        return out;
    }

    /** "size offset,offset,..." with offsets in the order of TYPES. The types can be declared in reverse order. */
    static String measure(Loader cl, String name, int[] n, boolean reverse) throws Exception {
        byte[] bytes = ClassFile.of().build(ClassDesc.of(name), cb -> {
            for (int i = 0; i < 5; i++) {
                int t = reverse ? 4 - i : i;
                for (int k = 0; k < n[t]; k++) cb.withField("" + TYPES.charAt(t) + k, DESC[t], ClassFile.ACC_PUBLIC);
            }
            cb.withSuperclass(ConstantDescs.CD_Object);
        });
        Class<?> c = cl.define(name, bytes);
        StringJoiner j = new StringJoiner(",");
        for (int t = 0; t < 5; t++)
            for (int k = 0; k < n[t]; k++) j.add("" + U.objectFieldOffset(c.getField("" + TYPES.charAt(t) + k)));
        return inst.getObjectSize(U.allocateInstance(c)) + " " + j;
    }

    static void check(String key, String got, int[] n, int header, int ref) {
        String[] p = got.split(" ", 2);
        int size = Integer.parseInt(p[0]), i = 0;
        int[] width = {1, 2, 4, 8, ref};
        boolean[] used = new boolean[size];
        Arrays.fill(used, 0, header, true);
        for (int t = 0; t < 5; t++) for (int k = 0; k < n[t]; k++) {
            int at = Integer.parseInt(p[1].split(",")[i++]);
            if (at % width[t] != 0) throw new IllegalStateException(key + " unaligned: " + got);
            for (int b = at; b < at + width[t]; b++) {
                if (used[b]) throw new IllegalStateException(key + " overlaps: " + got);
                used[b] = true;
            }
        }
        if (size % 8 != 0) throw new IllegalStateException(key + " size: " + got);
    }

    // ---- what the header holds

    static List<Object> header(boolean compact) {
        List<Object> out = new ArrayList<>();
        Object o = new Shop.Line(12, 250);
        out.add(state("new", o, compact, 1, 0, false));
        long before = youngCount();
        while (youngCount() == before) sink = new byte[100_000];
        out.add(state("gc", o, compact, 1, 1, false));
        System.identityHashCode(o);
        out.add(state("hash", o, compact, 1, 1, true));
        synchronized (o) { out.add(state("lock", o, compact, 0, 1, true)); }
        return out;
    }
    static volatile Object sink;

    static long youngCount() {
        for (var g : ManagementFactory.getGarbageCollectorMXBeans())
            if (g.getName().equals("G1 Young Generation")) return g.getCollectionCount();
        throw new IllegalStateException("Not running G1");
    }

    /** Reads the mark word and fails unless it decodes to what we know is true. */
    static Map<String, Object> state(String id, Object o, boolean compact, int lock, int age, boolean hashed) {
        long mark = U.getLong(o, 0L);
        int hash = (int) (mark >>> 11) & 0x7fffffff;
        int first = compact ? 8 : 12;
        if ((mark & 3) != lock || (mark >>> 3 & 15) != age || (hashed ? hash != System.identityHashCode(o) : hash != 0)
            || U.getInt(o, (long) first) != 12 || U.getInt(o, first + 4L) != 250)
            throw new IllegalStateException(id + ": unexpected header " + Long.toHexString(mark));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("lock", lock);
        m.put("age", age);
        m.put("hash", hash);
        return m;
    }

    // ---- familiar objects

    static Map<String, Object> sizes() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("object", inst.getObjectSize(new Object()));
        m.put("integer", inst.getObjectSize(Integer.valueOf(1000)));
        m.put("long", inst.getObjectSize(Long.valueOf(1000)));
        m.put("string", inst.getObjectSize("hello"));
        m.put("bytes5", inst.getObjectSize(new byte[5]));
        m.put("int0", inst.getObjectSize(new int[0]));
        m.put("int1", inst.getObjectSize(new int[1]));
        m.put("intBase", U.arrayBaseOffset(int[].class));
        return m;
    }

    /** One million pairs of ints, stored four ways. Every object is measured and added up. */
    static Map<String, Object> pairs() throws Exception {
        int n = 1_000_000;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("arrays", 2 * inst.getObjectSize(new int[n]));
        Shop.Line[] ls = new Shop.Line[n];
        long sum = inst.getObjectSize(ls);
        for (int i = 0; i < n; i++) sum += inst.getObjectSize(ls[i] = new Shop.Line(i, 250));
        m.put("lines", sum);
        ls = null;
        HashMap<Integer, Integer> h = new HashMap<>();
        for (int i = 0; i < n; i++) h.put(i + 1000, i + 1000);
        Field t = HashMap.class.getDeclaredField("table");
        t.setAccessible(true);
        sum = inst.getObjectSize(h) + inst.getObjectSize(t.get(h));
        for (var e : h.entrySet()) sum += inst.getObjectSize(e) + inst.getObjectSize(e.getKey()) + inst.getObjectSize(e.getValue());
        m.put("map", sum);
        return m;
    }

    static Shop.Line[] basket;
    /** The same report as jcmd GC.class_histogram, with one million Lines alive. */
    static List<Object> histogram() throws Exception {
        basket = new Shop.Line[1_000_000];
        for (int i = 0; i < basket.length; i++) basket[i] = new Shop.Line(i % 20, 250);
        String s = (String) ManagementFactory.getPlatformMBeanServer().invoke(
            new javax.management.ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
            new Object[]{new String[0]}, new String[]{String[].class.getName()});
        return new ArrayList<>(s.lines().limit(4).toList());
    }
}
