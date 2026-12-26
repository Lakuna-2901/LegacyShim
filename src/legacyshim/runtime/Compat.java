package legacyshim.runtime;

import java.lang.reflect.Array;
import java.util.*;

/**
 * Called from rewritten plugin code. Lives on the bootstrap class path (Boot-Class-Path),
 * so it may only use JDK types; Bukkit classes are reached through the Class passed in.
 */
public final class Compat {
    private Compat() {}

    public static int ceil(double v) { return (int) Math.ceil(v); }

    public static Object toArray(Collection<?> c, Class<?> element) {
        return c.toArray((Object[]) Array.newInstance(element, 0));
    }

    /** For YamlConfiguration.loadConfiguration(InputStream). Always UTF-8, as in the last versions that had it. */
    public static java.io.Reader reader(java.io.InputStream in) {
        if (in == null) throw new IllegalArgumentException("Stream cannot be null");
        return new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Old API could only return the narrower type; anything else was "no value". */
    public static Object castOrNull(Object o, Class<?> type) { return type.isInstance(o) ? o : null; }

    /** Numeric id -> LEGACY_ material, using the server's own table. Unknown ids fail loudly. */
    public static Object material(int id, Class<?> materialClass) {
        Object m;
        try {
            Class<?> evil = Class.forName(craftBukkit(materialClass.getClassLoader()) + ".legacy.CraftEvil", true, materialClass.getClassLoader());
            m = evil.getMethod("getMaterial", int.class).invoke(null, id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("legacyshim: server cannot translate numeric id " + id, e);
        }
        if (m == null) throw new IllegalArgumentException("legacyshim: unknown numeric material id " + id);
        return m;
    }

    public static Set<Object> materials(Set<?> byteIds, Class<?> materialClass) {
        if (byteIds == null) return null;
        Set<Object> out = new HashSet<>();
        // Block types are compared against modern materials, so LEGACY_ values must be converted.
        try {
            var fromLegacy = Class.forName(craftBukkit(materialClass.getClassLoader()) + ".legacy.CraftLegacy", true, materialClass.getClassLoader())
                    .getMethod("fromLegacy", materialClass);
            for (Object b : byteIds) out.add(fromLegacy.invoke(null, material(((Number) b).intValue() & 0xFF, materialClass)));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("legacyshim: server cannot convert legacy materials", e);
        }
        return out;
    }

    /** Rewrites a versioned CraftBukkit name only if it does not exist and the server's own package has it. */
    public static String className(String name, Class<?> caller) {
        if (name == null || !name.matches("org\\.bukkit\\.craftbukkit\\.v\\d+_\\d+_R\\d+\\..+")) return name;
        ClassLoader loader = caller.getClassLoader();
        if (exists(name, loader)) return name;
        String to = craftBukkit(loader) + name.replaceFirst("^org\\.bukkit\\.craftbukkit\\.v\\d+_\\d+_R\\d+", "");
        return exists(to, loader) ? to : name;
    }

    private static boolean exists(String name, ClassLoader loader) {
        try {
            Class.forName(name, false, loader);
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            return false;
        }
    }

    /** Package of the running CraftServer: unversioned on Paper, versioned on some hybrids. */
    private static String craftBukkit(ClassLoader loader) {
        try {
            Object server = Class.forName("org.bukkit.Bukkit", true, loader).getMethod("getServer").invoke(null);
            String p = server.getClass().getPackageName();
            if (p.startsWith("org.bukkit.craftbukkit")) return p;
        } catch (ReflectiveOperationException e) {
            // fall through to the unversioned package
        }
        return "org.bukkit.craftbukkit";
    }

    private static final Map<String, String> SOUNDS = new java.util.concurrent.ConcurrentHashMap<>();
    static {
        try (var in = Compat.class.getResourceAsStream("/legacyshim-sounds.txt")) {
            if (in != null) {
                for (String line : new String(in.readAllBytes(), "UTF-8").split("\n")) {
                    String[] p = line.trim().split("\\s+");
                    if (p.length == 2 && !p[0].startsWith("#")) SOUNDS.put(p[0], p[1]);
                }
            }
        } catch (java.io.IOException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Extra names from the user's rules (javaagent only; converted jars carry them in legacyshim-sounds.txt). */
    public static void addSounds(Map<String, String> extra) {
        SOUNDS.putAll(extra);
    }

    public static String soundName(String name) { return name == null ? null : SOUNDS.getOrDefault(name, name); }
}
