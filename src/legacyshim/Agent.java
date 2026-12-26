package legacyshim;

import java.io.*;
import java.lang.instrument.*;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.ProtectionDomain;
import java.util.*;
import java.util.jar.JarFile;

/** -javaagent:legacyshim.jar[=mode=report|rewrite,report=FILE,rules=FILE|DIR,lib=DIR] */
public final class Agent {
    private static final String PLUGIN_LOADER = "org.bukkit.plugin.java.PluginClassLoader";
    private static final Set<String> seen = new HashSet<>();
    private static Path reportFile;

    public static void premain(String args, Instrumentation inst) throws Exception {
        Map<String, String> opt = new HashMap<>(Map.of("mode", "report", "report", "legacyshim-report.txt"));
        if (args != null && !args.isBlank()) {
            for (String part : args.split(",")) {
                String[] kv = part.split("=", 2);
                if (kv.length != 2 || !List.of("mode", "report", "rules", "lib").contains(kv[0])) {
                    throw new IllegalArgumentException("[legacyshim] bad option: " + part);
                }
                opt.put(kv[0], kv[1]);
            }
        }
        String mode = opt.get("mode");
        if (!mode.equals("report") && !mode.equals("rewrite")) throw new IllegalArgumentException("[legacyshim] mode: " + mode);
        boolean rewrite = mode.equals("rewrite");
        reportFile = Path.of(opt.get("report"));
        Rules rules = Rules.load(opt.containsKey("rules") ? Path.of(opt.get("rules")) : null);
        rules.sources.forEach(s -> log("RULES " + s));
        // Libraries the user supplies for old plugins. None are bundled.
        if (opt.containsKey("lib")) {
            try (var jars = Files.newDirectoryStream(Path.of(opt.get("lib")), "*.jar")) {
                for (Path jar : jars) {
                    inst.appendToBootstrapClassLoaderSearch(new JarFile(jar.toFile()));
                    log("library " + jar.getFileName());
                }
            }
        }
        log("mode=" + mode);
        Map<ClassLoader, Transformer> transformers = Collections.synchronizedMap(new WeakHashMap<>());
        inst.addTransformer(new ClassFileTransformer() {
            @Override public byte[] transform(ClassLoader loader, String name, Class<?> redefined,
                                              ProtectionDomain domain, byte[] bytes) {
                if (loader == null || !loader.getClass().getName().equals(PLUGIN_LOADER)) return null;
                try {
                    // The real plugin loader's getResource only sees its own jar, so ask the parent first.
                    Transformer t = transformers.computeIfAbsent(loader,
                            l -> {
                                ClassIndex index = new ClassIndex(l.getParent(), l, ClassLoader.getSystemClassLoader());
                                legacyshim.runtime.Compat.addSounds(rules.sounds(index));
                                rules.unusable(index).forEach(u -> log("NOTE rule cannot apply: " + u));
                                return new Transformer(index, rules);
                            });
                    Transformer.Result r = t.transform(bytes);
                    String jar = domain == null || domain.getCodeSource() == null ? "?"
                            : new File(domain.getCodeSource().getLocation().getPath()).getName();
                    for (var f : r.findings()) {
                        String kind = f.kind().equals("REWRITE") ? (rewrite ? "REWRITTEN" : "WOULD-REWRITE") : f.kind();
                        log(kind + " [" + jar + "] " + f.where() + " : " + f.what());
                    }
                    return rewrite ? r.bytes() : null;
                } catch (Throwable e) {
                    log("ERROR " + name + " left unchanged: " + e);
                    return null;
                }
            }
        });
    }

    private static synchronized void log(String line) {
        if (!seen.add(line)) return;
        System.out.println("[legacyshim] " + line);
        if (reportFile == null) return;
        try {
            Files.writeString(reportFile, line + System.lineSeparator(), StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("[legacyshim] cannot write report: " + e);
        }
    }

    /** Offline: java -jar legacyshim.jar analyze --api a.jar[:b.jar] [--rules FILE|DIR] plugin.jar... ; executes and writes nothing. */
    public static void main(String[] args) throws Exception {
        if (args.length < 4 || !args[0].equals("analyze") || !args[1].equals("--api")) {
            System.err.println("usage: java -jar legacyshim.jar analyze --api <server-api.jar[:more.jar]> [--rules <file|folder>] <plugin.jar>...");
            System.exit(2);
        }
        List<URL> api = new ArrayList<>();
        for (String p : args[2].split(File.pathSeparator)) {
            if (!Files.isRegularFile(Path.of(p))) throw new FileNotFoundException(p);
            api.add(Path.of(p).toUri().toURL());
        }
        boolean extra = args[3].equals("--rules");
        if (extra && args.length < 6) throw new IllegalArgumentException("--rules needs a file or folder, then a plugin jar");
        Rules rules = Rules.load(extra ? Path.of(args[4]) : null);
        rules.sources.forEach(s -> System.out.println("RULES " + s));
        for (int i = extra ? 5 : 3; i < args.length; i++) {
            List<URL> urls = new ArrayList<>(api);
            urls.add(Path.of(args[i]).toUri().toURL());
            int rewritable = 0, refused = 0, unresolved = 0;
            try (var cl = new URLClassLoader(urls.toArray(URL[]::new), ClassLoader.getPlatformClassLoader());
                 var jar = new JarFile(args[i])) {
                Transformer t = new Transformer(new ClassIndex(cl), rules);
                for (var e : jar.stream().filter(x -> x.getName().endsWith(".class")).toList()) {
                    try (var in = jar.getInputStream(e)) {
                        for (var f : t.transform(in.readAllBytes()).findings()) {
                            System.out.println("  " + f.kind() + " " + f.where() + " : " + f.what());
                            if (f.kind().equals("REWRITE")) rewritable++;
                            else if (f.kind().equals("REFUSED")) refused++;
                            else unresolved++;
                        }
                    } catch (RuntimeException ex) {
                        System.out.println("  ERROR " + e.getName() + ": " + ex);
                        unresolved++;
                    }
                }
            }
            System.out.printf("%s: rewritable=%d refused=%d unresolved=%d%n", args[i], rewritable, refused, unresolved);
        }
        System.out.println("note: the server's own conversion is not applied here, so unresolved may include things it repairs. Use /legacyshim scan for that.");
    }
}
