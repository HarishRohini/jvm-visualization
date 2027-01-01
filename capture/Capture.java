import com.sun.jdi.*;
import com.sun.jdi.event.*;
import com.sun.jdi.request.*;
import java.io.*;
import java.lang.classfile.*;
import java.lang.classfile.attribute.CodeAttribute;
import java.lang.classfile.instruction.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import java.util.spi.ToolProvider;

/**
 * Captures everything chapter 1 shows. Run from the repository root with JDK 25:
 *
 *   java capture/Capture.java
 *
 * 1. Compiles sample/ and reads the bytecode with the ClassFile API.
 * 2. Replays each example in a small interpreter, recording frames, stacks and objects.
 *    (A debugger cannot read the operand stack, so the stack has to come from a replay.)
 * 3. Steps through the same calls in a real JVM with the debugger interface, and fails unless
 *    the instructions executed, the int locals and the results all match the replay.
 * 4. Fails unless the instructions also match javap's output.
 */
public class Capture {
    static final Path OUT = Path.of("out");

    record Obj(int id, String type, Map<String, Object> fields, String lambda, Object captured) {}
    record Ins(int at, String text, int line, Instruction op, int jump) {}
    record Method(String key, String owner, String name, String desc, boolean isStatic, int maxStack, int maxLocals,
                  List<Ins> code, List<Object[]> vars) {
        int index(int at) {
            for (int i = 0; i < code.size(); i++) if (code.get(i).at == at) return i;
            throw new IllegalStateException(key + " has no instruction at " + at);
        }
        String var(int slot, int at) {
            for (Object[] v : vars)
                if ((int) v[0] == slot && at >= (int) v[1] && at < (int) v[2]) return (String) v[3];
            return null;
        }
    }
    static class Frame {
        final Method m; final Object[] locals; final Deque<Object> stack = new ArrayDeque<>(); int pc = 0;
        Frame(Method m) { this.m = m; locals = new Object[m.maxLocals]; }
        void push(Object o) { stack.addLast(o); }
        Object pop() { return stack.removeLast(); }
        int popInt() { return (Integer) pop(); }
    }
    record Run(String label, String method, Object[] args) {}
    record Example(String id, List<Run> runs) {}
    record Seen(String method, int at, Map<String, Integer> ints) {}

    static final Map<String, Method> METHODS = new LinkedHashMap<>();
    static final Map<String, List<String>> FIELDS = new HashMap<>();
    static List<Obj> heap;

    public static void main(String[] a) throws Exception {
        compile();
        for (String c : List.of("Shop", "Shop$Line", "Shop$TenPercent", "Shop$NoDiscount")) read(c);
        checkJavap();

        List<Example> examples = List.of(
            new Example("arithmetic", List.of(
                new Run("total(12, 250)", "Shop.total", new Object[]{12, 250}),
                new Run("total(3, 250)", "Shop.total", new Object[]{3, 250}))),
            new Example("object", List.of(new Run("line(12, 250)", "Shop.line", new Object[]{12, 250}))),
            new Example("calls", List.of(
                new Run("with TenPercent", "Shop.checkout", new Object[]{"Line", "TenPercent"}),
                new Run("with NoDiscount", "Shop.checkout", new Object[]{"Line", "NoDiscount"}))),
            new Example("lambda", List.of(
                new Run("First call", "Shop.withCoupon", new Object[]{3000, 500}),
                new Run("Second call", "Shop.withCoupon", new Object[]{3000, 500}))));

        List<List<Seen>> real = debug();
        Map<String, Object> json = new LinkedHashMap<>(), exs = new LinkedHashMap<>();
        Set<String> used = new LinkedHashSet<>();
        int n = 0, steps = 0;
        for (Example e : examples) {
            List<Object> runs = new ArrayList<>();
            for (Run r : e.runs) {
                List<Seen> mine = new ArrayList<>();
                Map<String, Object> t = replay(r, mine, used);
                compare(r.label, mine, real.get(n++));
                steps += mine.size();
                runs.add(t);
            }
            exs.put(e.id, runs);
        }
        if (n != real.size()) throw new IllegalStateException("Shop.main runs " + real.size() + " examples, expected " + n);
        used.add("Shop.units");

        Map<String, Object> ms = new LinkedHashMap<>();
        for (String k : used) ms.put(k, describe(METHODS.get(k)));
        json.put("jdk", System.getProperty("java.runtime.version"));
        json.put("source", Files.readAllLines(Path.of("sample/Shop.java")));
        json.put("methods", ms);
        json.put("examples", exs);
        json.put("javap", javapTotal());
        json.put("flags", flags());
        json.put("lambdaClasses", lambdaClasses());
        String s = toJson(json);
        Files.writeString(Path.of("data/01-bytecode.json"), s + "\n");
        // The same data as a script, so the page also works when opened straight from disk.
        Files.writeString(Path.of("site/01-bytecode/capture.js"), "window.CAPTURE = " + s + ";\n");
        System.out.println("OK: " + n + " runs, " + steps + " instructions match a real JVM. flags=" + json.get("flags")
            + " lambda classes=" + json.get("lambdaClasses"));
    }

    // ---- reading class files

    static void compile() throws IOException {
        Files.createDirectories(OUT);
        int rc = ToolProvider.findFirst("javac").orElseThrow().run(System.out, System.err,
            "-g", "-d", OUT.toString(), "sample/Shop.java", "sample/FirstLambda.java");
        if (rc != 0) throw new IllegalStateException("javac failed");
    }

    static String shortName(String internal) {
        String s = internal.substring(internal.lastIndexOf('/') + 1);
        return s.startsWith("Shop$") ? s.substring(5) : s;
    }

    static void read(String cls) throws IOException {
        ClassModel cm = ClassFile.of().parse(OUT.resolve(cls + ".class"));
        String owner = shortName(cls);
        FIELDS.put(owner, cm.fields().stream().map(f -> f.fieldName().stringValue()).toList());
        for (MethodModel mm : cm.methods()) {
            Optional<CodeAttribute> oc = mm.findAttribute(Attributes.code());
            if (oc.isEmpty()) continue;
            CodeAttribute ca = oc.get();
            List<Ins> code = new ArrayList<>();
            List<Object[]> vars = new ArrayList<>();
            int at = 0, line = 0;
            for (CodeElement el : ca) {
                switch (el) {
                    case LineNumber l -> line = l.line();
                    case java.lang.classfile.instruction.LocalVariable v -> vars.add(new Object[]{v.slot(), ca.labelToBci(v.startScope()),
                        ca.labelToBci(v.endScope()), v.name().stringValue()});
                    case Instruction i -> {
                        int jump = i instanceof BranchInstruction b ? ca.labelToBci(b.target()) : -1;
                        code.add(new Ins(at, text(i, jump), line, i, jump));
                        at += i.sizeInBytes();
                    }
                    default -> { }
                }
            }
            String name = mm.methodName().stringValue(), key = owner + "." + name;
            METHODS.put(key, new Method(key, owner, name, mm.methodType().stringValue(),
                mm.flags().has(java.lang.reflect.AccessFlag.STATIC), ca.maxStack(), ca.maxLocals(), code, vars));
        }
    }

    static String text(Instruction i, int jump) {
        String op = i.opcode().name().toLowerCase();
        return switch (i) {
            case ConstantInstruction.ArgumentConstantInstruction c -> op + " " + c.constantValue();
            case BranchInstruction b -> op + " " + jump;
            case NewObjectInstruction o -> op + " " + shortName(o.className().asInternalName());
            case FieldInstruction f -> op + " " + shortName(f.owner().asInternalName()) + "." + f.name().stringValue();
            case InvokeInstruction v -> op + " " + shortName(v.owner().asInternalName()) + "." + v.name().stringValue();
            case InvokeDynamicInstruction d -> op + " " + d.name().stringValue();
            case IncrementInstruction c -> op + " " + c.slot() + " " + c.constant();
            case LoadInstruction l when !op.contains("_") -> op + " " + l.slot();
            case StoreInstruction l when !op.contains("_") -> op + " " + l.slot();
            default -> op;
        };
    }

    static Map<String, Object> describe(Method m) {
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("stack", m.maxStack);
        o.put("locals", m.maxLocals);
        o.put("code", m.code.stream().map(i -> List.of(i.at, i.text, i.line)).toList());
        return o;
    }

    // ---- replay

    static Map<String, Object> replay(Run r, List<Seen> seen, Set<String> used) {
        heap = new ArrayList<>();
        Deque<Frame> frames = new ArrayDeque<>();
        Frame f = new Frame(METHODS.get(r.method));
        for (int i = 0; i < r.args.length; i++) {
            f.locals[i] = !(r.args[i] instanceof String s) ? r.args[i]
                : s.equals("Line") ? alloc("Line", new LinkedHashMap<>(Map.of("qty", 12)), "price", 250)
                : alloc(s, new LinkedHashMap<>(), null, null);
        }
        frames.addLast(f);
        List<Object> steps = new ArrayList<>();
        steps.add(snap(frames, null, null, "A new frame for " + f.m.name));
        Object result = null;
        while (!frames.isEmpty()) {
            f = frames.getLast();
            used.add(f.m.key);
            Ins in = f.m.code.get(f.pc);
            seen.add(new Seen(f.m.key, in.at, ints(f, in.at)));
            f.pc++;
            Object[] done = step(frames, f, in);
            if (frames.isEmpty()) result = done[1];
            steps.add(snap(frames, f.m, in, (String) done[0]));
        }
        Object actual = result instanceof Integer ? invoke(r) : null;
        if (result instanceof Integer && !result.equals(actual))
            throw new IllegalStateException(r.label + ": replay gives " + result + ", Java gives " + actual);
        Map<String, Object> o = new LinkedHashMap<>();
        o.put("label", r.label);
        o.put("method", r.method);
        o.put("result", show(result));
        o.put("steps", steps);
        return o;
    }

    static Obj alloc(String type, Map<String, Object> fields, String extra, Object value) {
        if (extra != null) fields.put(extra, value);
        Obj o = new Obj(heap.size() + 1, type, fields, null, null);
        heap.add(o);
        return o;
    }

    static Object[] step(Deque<Frame> frames, Frame f, Ins in) {
        String say;
        switch (in.op) {
            case LoadInstruction l -> {
                Object v = f.locals[l.slot()];
                f.push(v);
                say = "Push " + f.m.var(l.slot(), in.at) + ": " + show(v);
            }
            case StoreInstruction s -> {
                Object v = f.pop();
                f.locals[s.slot()] = v;
                say = "Store " + show(v) + " in " + f.m.var(s.slot(), in.at + in.op.sizeInBytes());
            }
            case ConstantInstruction c -> {
                f.push(((Number) c.constantValue()).intValue());
                say = "Push the constant " + c.constantValue();
            }
            case OperatorInstruction o -> {
                int b = f.popInt(), a = f.popInt();
                int v = switch (o.opcode()) {
                    case IADD -> a + b; case ISUB -> a - b; case IMUL -> a * b; case IDIV -> a / b;
                    default -> throw new IllegalStateException("No replay for " + in.text);
                };
                String sign = switch (o.opcode()) { case IADD -> "+"; case ISUB -> "−"; case IMUL -> "×"; default -> "÷"; };
                f.push(v);
                say = a + " " + sign + " " + b + " = " + v;
            }
            case BranchInstruction b when b.opcode() == Opcode.IF_ICMPLT -> {
                int y = f.popInt(), x = f.popInt();
                if (x < y) f.pc = f.m.index(in.jump);
                say = "Is " + x + " less than " + y + "? " + (x < y ? "Yes, jump to " + in.jump : "No, carry on");
            }
            case NewObjectInstruction n -> {
                String t = shortName(n.className().asInternalName());
                Map<String, Object> fs = new LinkedHashMap<>();
                for (String k : FIELDS.get(t)) fs.put(k, 0);
                f.push(alloc(t, fs, null, null));
                say = "Allocate a " + t + " and push its reference";
            }
            case StackInstruction d when d.opcode() == Opcode.DUP -> {
                f.push(f.stack.getLast());
                say = "Copy the top reference";
            }
            case FieldInstruction x when x.opcode() == Opcode.GETFIELD -> {
                Obj o = (Obj) f.pop();
                Object v = o.fields.get(x.name().stringValue());
                f.push(v);
                say = "Read " + x.name().stringValue() + " from " + show(o) + ": " + v;
            }
            case FieldInstruction x when x.opcode() == Opcode.PUTFIELD -> {
                Object v = f.pop();
                Obj o = (Obj) f.pop();
                o.fields.put(x.name().stringValue(), v);
                say = "Write " + show(v) + " into " + x.name().stringValue();
            }
            case InvokeDynamicInstruction d -> {
                Object captured = f.pop();
                Obj o = new Obj(heap.size() + 1, "Lambda", new LinkedHashMap<>(Map.of("coupon", captured)),
                    "Shop.lambda$withCoupon$0", captured);
                heap.add(o);
                f.push(o);
                say = "Get an object for the lambda";
            }
            case InvokeInstruction v -> {
                String owner = shortName(v.owner().asInternalName()), name = v.name().stringValue();
                int n = v.typeSymbol().parameterCount();
                Object[] args = new Object[n];
                for (int i = n - 1; i >= 0; i--) args[i] = f.pop();
                Obj self = v.opcode() == Opcode.INVOKESTATIC ? null : (Obj) f.pop();
                if (owner.equals("Record")) {
                    say = "Call Record’s constructor, which does nothing";
                    break;
                }
                Method target;
                List<Object> locals = new ArrayList<>();
                if (self != null && self.lambda != null) {
                    target = METHODS.get(self.lambda);
                    locals.add(self.captured);
                } else {
                    boolean dispatch = v.opcode() == Opcode.INVOKEVIRTUAL || v.opcode() == Opcode.INVOKEINTERFACE;
                    target = METHODS.get((dispatch ? self.type : owner) + "." + name);
                    if (self != null) locals.add(self);
                }
                locals.addAll(Arrays.asList(args));
                Frame g = new Frame(target);
                for (int i = 0; i < locals.size(); i++) g.locals[i] = locals.get(i);
                frames.addLast(g);
                say = "Call " + (name.equals("<init>") ? owner + "’s constructor" : target.key.contains("lambda$") ? "the lambda’s body" : target.key);
            }
            case ReturnInstruction r -> {
                Object v = r.opcode() == Opcode.RETURN ? null : f.pop();
                frames.removeLast();
                if (!frames.isEmpty() && v != null) frames.getLast().push(v);
                say = v == null ? "Return, with no value" : "Return " + show(v) + " to the caller";
                return new Object[]{say, v};
            }
            default -> throw new IllegalStateException("No replay for " + in.text);
        }
        return new Object[]{say, null};
    }

    static Map<String, Integer> ints(Frame f, int at) {
        Map<String, Integer> m = new TreeMap<>();
        for (int i = 0; i < f.locals.length; i++)
            if (f.locals[i] instanceof Integer v && f.m.var(i, at) != null) m.put(f.m.var(i, at), v);
        return m;
    }

    static Object show(Object v) { return v instanceof Obj o ? o.type + " #" + o.id : v; }

    static Map<String, Object> snap(Deque<Frame> frames, Method ran, Ins in, String say) {
        Map<String, Object> s = new LinkedHashMap<>();
        if (in != null) { s.put("m", ran.key); s.put("at", in.at); }
        s.put("say", say);
        List<Object> fs = new ArrayList<>();
        for (Frame f : frames) {
            List<Object> locals = new ArrayList<>();
            for (int i = 0; i < f.locals.length; i++) {
                String name = null;
                for (Object[] v : f.m.vars) if ((int) v[0] == i) name = (String) v[3];
                locals.add(Arrays.asList(name, show(f.locals[i])));
            }
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("m", f.m.key);
            o.put("locals", locals);
            o.put("stack", f.stack.stream().map(Capture::show).toList());
            fs.add(o);
        }
        s.put("frames", fs);
        List<Object> hs = new ArrayList<>();
        for (Obj o : heap) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", show(o));
            m.put("fields", new LinkedHashMap<>(o.fields));
            hs.add(m);
        }
        s.put("heap", hs);
        return s;
    }

    /** Calls the real method by reflection. */
    static Object invoke(Run r) {
        try (var cl = new java.net.URLClassLoader(new java.net.URL[]{OUT.toUri().toURL()})) {
            Class<?> shop = cl.loadClass("Shop");
            Object[] args = r.args.clone();
            for (int i = 0; i < args.length; i++)
                if (args[i] instanceof String s) {
                    var c = cl.loadClass("Shop$" + s).getDeclaredConstructors()[0];
                    c.setAccessible(true);
                    args[i] = s.equals("Line") ? c.newInstance(12, 250) : c.newInstance();
                }
            for (var m : shop.getDeclaredMethods())
                if (r.method.equals("Shop." + m.getName())) { m.setAccessible(true); return m.invoke(null, args); }
            throw new IllegalStateException("No method " + r.method);
        } catch (ReflectiveOperationException | IOException e) { throw new IllegalStateException(e); }
    }

    // ---- the same calls in a real JVM

    static List<List<Seen>> debug() throws Exception {
        var conn = Bootstrap.virtualMachineManager().defaultConnector();
        var args = conn.defaultArguments();
        args.get("main").setValue("Shop");
        args.get("options").setValue("-cp " + OUT);
        VirtualMachine vm = conn.launch(args);
        drain(vm.process().getInputStream());
        drain(vm.process().getErrorStream());
        List<List<Seen>> runs = new ArrayList<>();
        List<Seen> cur = null;
        MethodEntryRequest entry = vm.eventRequestManager().createMethodEntryRequest();
        entry.addClassFilter("Shop");
        entry.setSuspendPolicy(EventRequest.SUSPEND_ALL);
        entry.enable();
        vm.resume();
        try {
            while (true) {
                EventSet set = vm.eventQueue().remove();
                for (Event e : set) {
                    if (e instanceof MethodEntryEvent me && me.method().name().equals("main")) {
                        entry.disable();
                        StepRequest st = vm.eventRequestManager().createStepRequest(me.thread(), StepRequest.STEP_MIN, StepRequest.STEP_INTO);
                        st.addClassFilter("Shop*");
                        st.enable();
                    } else if (e instanceof StepEvent se) {
                        Location loc = se.location();
                        String cls = loc.declaringType().name();
                        if (cls.contains("Lambda")) continue; // the small class that the JVM generates
                        String m = shortName(cls) + "." + loc.method().name();
                        if (m.equals("Shop.main")) { cur = null; continue; }
                        StackFrame sf = se.thread().frame(0);
                        if (cur == null) {
                            if (m.endsWith("<init>")) continue; // arguments that main builds
                            runs.add(cur = new ArrayList<>());
                        }
                        Map<String, Integer> ints = new TreeMap<>();
                        for (var v : sf.visibleVariables())
                            if (sf.getValue(v) instanceof IntegerValue iv) ints.put(v.name(), iv.value());
                        cur.add(new Seen(m, (int) loc.codeIndex(), ints));
                    }
                }
                set.resume();
            }
        } catch (VMDisconnectedException end) {
            return runs;
        }
    }

    static void drain(InputStream in) {
        Thread.ofVirtual().start(() -> { try { in.transferTo(OutputStream.nullOutputStream()); } catch (IOException e) { } });
    }

    static void compare(String label, List<Seen> mine, List<Seen> real) {
        for (int i = 0; i < Math.max(mine.size(), real.size()); i++) {
            Seen a = i < mine.size() ? mine.get(i) : null, b = i < real.size() ? real.get(i) : null;
            if (!Objects.equals(a, b))
                throw new IllegalStateException(label + ", step " + (i + 1) + ": replay " + a + ", real JVM " + b);
        }
    }

    // ---- javap, flags, class loading

    static String javap(String... args) {
        var w = new StringWriter();
        ToolProvider.findFirst("javap").orElseThrow().run(new PrintWriter(w, true), new PrintWriter(w, true), args);
        return w.toString();
    }

    static void checkJavap() {
        String txt = javap("-c", "-p", "-cp", OUT.toString(), "Shop", "Shop$Line", "Shop$TenPercent", "Shop$NoDiscount");
        List<String> theirs = new ArrayList<>(), mine = new ArrayList<>();
        Matcher m = Pattern.compile("(?m)^\\s+(\\d+): (\\w+)").matcher(txt);
        while (m.find()) theirs.add(m.group(1) + " " + m.group(2));
        for (Method x : METHODS.values()) for (Ins i : x.code) mine.add(i.at + " " + i.text.split(" ")[0]);
        if (!theirs.equals(mine)) throw new IllegalStateException("javap disagrees:\n" + theirs + "\n" + mine);
    }

    static List<String> javapTotal() {
        List<String> out = new ArrayList<>();
        boolean in = false;
        for (String l : javap("-c", "-l", "-p", "-cp", OUT.toString(), "Shop").lines().toList()) {
            if (l.contains(" total(")) in = true;
            else if (in && l.isBlank()) break;
            if (in) out.add(l.startsWith("  ") ? l.substring(2) : l);
        }
        return out;
    }

    static List<String> java(String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString()));
        cmd.addAll(List.of(args));
        Process p = new ProcessBuilder(cmd).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        List<String> lines = new BufferedReader(new InputStreamReader(p.getInputStream())).lines().toList();
        if (p.waitFor() != 0) throw new IllegalStateException("Failed: " + cmd);
        return lines;
    }

    static Map<String, Object> flags() throws Exception {
        Map<String, Object> o = new LinkedHashMap<>();
        for (String l : java("-XX:+PrintFlagsFinal", "-version")) {
            String[] p = l.trim().split("\\s+");
            if (p.length > 3 && Set.of("MaxInlineSize", "FreqInlineSize", "DontCompileHugeMethods").contains(p[1]))
                o.put(p[1], p[3].equals("true") ? true : Integer.valueOf(p[3]));
        }
        if (o.size() != 3) throw new IllegalStateException("Flags missing: " + o);
        return o;
    }

    /** Classes loaded by the first and the second call to withCoupon. */
    static List<Object> lambdaClasses() throws Exception {
        int[] n = new int[3];
        int part = 0;
        for (String l : java("-Xlog:class+load", "-cp", OUT.toString(), "FirstLambda")) {
            if (l.startsWith("MARK")) part++;
            else if (part == 1 || part == 2) if (l.contains("source:")) n[part]++;
        }
        if (part != 3) throw new IllegalStateException("Markers missing");
        return List.of(n[1], n[2]);
    }

    // ---- JSON

    static String toJson(Object o) {
        return switch (o) {
            case null -> "null";
            case Map<?, ?> m -> {
                StringJoiner j = new StringJoiner(",", "{", "}");
                m.forEach((k, v) -> j.add(toJson(k) + ":" + toJson(v)));
                yield j.toString();
            }
            case List<?> l -> {
                StringJoiner j = new StringJoiner(",", "[", "]");
                l.forEach(v -> j.add(toJson(v)));
                yield j.toString();
            }
            case Number n -> n.toString();
            case Boolean b -> b.toString();
            default -> "\"" + o.toString().replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("<", "\\u003c") + "\"";
        };
    }
}
