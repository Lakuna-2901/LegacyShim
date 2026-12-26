package legacyshim;

import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.*;

/** Reads class members from class files. Never loads or initialises a class. */
final class ClassIndex {
    record Member(String owner, String name, String desc, int access) {
        boolean isStatic() { return (access & Opcodes.ACC_STATIC) != 0; }
    }
    record Info(int access, String superName, String[] interfaces, List<Member> methods, List<Member> fields) {
        boolean isInterface() { return (access & Opcodes.ACC_INTERFACE) != 0; }
    }

    /** Weak: the agent keys a WeakHashMap by plugin loader, and this index is reachable from its values. */
    private final List<WeakReference<ClassLoader>> loaders = new ArrayList<>();
    private final Map<String, Optional<Info>> cache = new ConcurrentHashMap<>();

    ClassIndex(ClassLoader... loaders) {
        for (ClassLoader l : loaders) if (l != null) this.loaders.add(new WeakReference<>(l));
    }

    Info get(String name) {
        Optional<Info> cached = cache.get(name);
        if (cached == null) { cached = Optional.ofNullable(read(name)); cache.put(name, cached); }
        return cached.orElse(null);
    }

    static boolean isServer(String internal) {
        return internal.startsWith("org/bukkit/") || internal.startsWith("org/spigotmc/") || internal.startsWith("net/minecraft/");
    }

    /** True only when the class exists and the first loader (the server) does not have it. */
    boolean onlyInPlugin(String name) {
        ClassLoader server = loaders.isEmpty() ? null : loaders.get(0).get();
        return server != null && get(name) != null && server.getResource(name + ".class") == null;
    }

    private final Map<String, Boolean> serverTypes = new ConcurrentHashMap<>();

    /** True for server classes and for any class that extends or implements one. */
    boolean touchesServer(String name) {
        if (isServer(name) || name.startsWith(Support.PREFIX)) return true;
        if (name.startsWith("java/") || name.startsWith("[")) return false;
        Boolean known = serverTypes.get(name);
        if (known != null) return known;
        serverTypes.put(name, false); // guards against a malformed, cyclic hierarchy
        Info i = get(name);
        boolean yes = i != null && (i.superName() != null && touchesServer(i.superName())
                || Arrays.stream(i.interfaces()).anyMatch(this::touchesServer));
        serverTypes.put(name, yes);
        return yes;
    }

    private Info read(String name) {
        for (WeakReference<ClassLoader> ref : loaders) {
            ClassLoader l = ref.get();
            if (l == null) continue;
            try (InputStream in = l.getResourceAsStream(name + ".class")) {
                if (in != null) return parse(name, in.readAllBytes());
            } catch (java.io.IOException ignored) {
                // try the next loader
            }
        }
        byte[] standIn = name.startsWith(Support.PREFIX) ? Support.bytes(name) : null;
        return standIn == null ? null : parse(name, standIn);
    }

    private static Info parse(String name, byte[] bytes) {
        List<Member> methods = new ArrayList<>(), fields = new ArrayList<>();
        Object[] head = new Object[3];
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
            public void visit(int v, int access, String n, String sig, String sup, String[] itf) {
                head[0] = access; head[1] = sup; head[2] = itf;
            }
            public MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
                methods.add(new Member(name, n, d, a)); return null;
            }
            public FieldVisitor visitField(int a, String n, String d, String s, Object value) {
                fields.add(new Member(name, n, d, a)); return null;
            }
        }, ClassReader.SKIP_CODE);
        return new Info((Integer) head[0], (String) head[1], (String[]) head[2], methods, fields);
    }

    /** All types in the hierarchy. complete[0] is cleared when a parent cannot be read. */
    private List<Info> hierarchy(String name, boolean[] complete) {
        List<Info> out = new ArrayList<>();
        Deque<String> todo = new ArrayDeque<>(List.of(name));
        Set<String> seen = new HashSet<>();
        while (!todo.isEmpty()) {
            String n = todo.poll();
            if (!seen.add(n)) continue;
            Info i = get(n);
            if (i == null) { complete[0] = false; continue; }
            out.add(i);
            if (i.superName() != null) todo.add(i.superName());
            todo.addAll(Arrays.asList(i.interfaces()));
        }
        return out;
    }

    List<Member> methods(String owner, String name, boolean[] complete) {
        return hierarchy(owner, complete).stream().flatMap(i -> i.methods().stream())
                .filter(m -> m.name().equals(name)).toList();
    }

    /** Constructors declared by the class itself. */
    List<Member> constructors(String owner) {
        Info i = get(owner);
        return i == null ? List.of() : i.methods().stream().filter(m -> m.name().equals("<init>")).toList();
    }

    List<Member> fields(String owner, String name, boolean[] complete) {
        return hierarchy(owner, complete).stream().flatMap(i -> i.fields().stream()).filter(f -> f.name().equals(name)).toList();
    }

    boolean hasFieldNamed(String owner, String name) {
        return hierarchy(owner, new boolean[]{true}).stream().flatMap(i -> i.fields().stream()).anyMatch(f -> f.name().equals(name));
    }

    /** A public field that is static exactly when the instruction needs it. */
    boolean hasUsableField(String owner, String name, String desc, boolean isStatic) {
        return hierarchy(owner, new boolean[]{true}).stream().flatMap(i -> i.fields().stream()).anyMatch(f -> f.name().equals(name)
                && f.desc().equals(desc) && f.isStatic() == isStatic && (f.access() & Opcodes.ACC_PUBLIC) != 0);
    }

    boolean isPublic(String name) {
        Info i = get(name);
        return i != null && (i.access() & Opcodes.ACC_PUBLIC) != 0;
    }

    boolean isAssignable(String from, String to) {
        if (from.equals(to) || to.equals("java/lang/Object")) return true;
        Info i = get(from);
        if (i == null) return false;
        if (i.superName() != null && isAssignable(i.superName(), to)) return true;
        for (String s : i.interfaces()) if (isAssignable(s, to)) return true;
        return false;
    }
}
