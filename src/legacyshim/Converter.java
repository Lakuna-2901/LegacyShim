package legacyshim;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.util.regex.*;

/** Writes a converted COPY of a plugin jar. The source is only ever read. */
public final class Converter {
    /** byServer: broken as written, but repaired by the server's own conversion when it loads the plugin. */
    public record Outcome(int rewritten, int byServer, int refused, int unresolved, List<String> lines, Path written, int userRules, int unusableRules) {
        public int blocking() { return refused + unresolved; }
    }

    /** The conversion the server itself applies to every plugin class while loading it. */
    public interface ServerPass { byte[] process(String path, byte[] classBytes) throws Exception; }

    private static final Pattern NAME = Pattern.compile("(?m)^name:\\s*['\"]?([A-Za-z0-9_.\\- ]+?)['\"]?\\s*(#.*)?$");

    private final ClassLoader server;
    private final String craftBukkit;
    private final ServerPass serverPass;
    private final Path extraRules;

    public Converter(ClassLoader server, String craftBukkitPackage) { this(server, craftBukkitPackage, null); }

    /** serverPass == null: everything the server might repair is counted as unresolved. */
    public Converter(ClassLoader server, String craftBukkitPackage, ServerPass serverPass) { this(server, craftBukkitPackage, serverPass, null); }

    /** extraRules: a rule file, a folder of *.rules files, or null. Read again for every conversion. */
    public Converter(ClassLoader server, String craftBukkitPackage, ServerPass serverPass, Path extraRules) {
        this.extraRules = extraRules;
        this.serverPass = serverPass;
        this.server = server;
        if (!craftBukkitPackage.startsWith("org.bukkit.craftbukkit")) craftBukkitPackage = "org.bukkit.craftbukkit";
        this.craftBukkit = craftBukkitPackage.replace('.', '/') + "/";
    }

    public static String pluginName(Path jar) throws IOException {
        try (var j = new JarFile(jar.toFile())) {
            if (j.getEntry("paper-plugin.yml") != null) throw new IOException("paper-plugin.yml 形式は対象外です");
            var yml = j.getEntry("plugin.yml");
            if (yml == null) throw new IOException("plugin.yml がありません");
            try (var in = j.getInputStream(yml)) {
                Matcher m = NAME.matcher(new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r", "").replace("\uFEFF", ""));
                if (!m.find()) throw new IOException("plugin.yml の name を読めません");
                return m.group(1);
            }
        }
    }

    /** target == null scans only. With unresolved references, nothing is written unless force. */
    public Outcome convert(Path source, Path target, boolean force) throws Exception {
        Rules rules = Rules.load(extraRules);
        rules.craftBukkit = craftBukkit;
        List<String> lines = new ArrayList<>();
        rules.sources.forEach(s -> lines.add("RULES " + s));
        Map<String, String> sounds;
        int unusable;
        Set<String> used;
        Map<String, byte[]> entries = new LinkedHashMap<>();
        int rewritten = 0, byServer = 0, refused = 0, unresolved = 0;
        try (var own = new URLClassLoader(new URL[]{source.toUri().toURL()}, null);
             var jar = new JarFile(source.toFile(), false)) {
            ClassIndex index = new ClassIndex(server, own, ClassLoader.getSystemClassLoader());
            sounds = rules.sounds(index);
            List<String> notes = rules.unusable(index);
            unusable = notes.size();
            notes.forEach(u -> lines.add("NOTE rule cannot apply: " + u));
            Transformer t = new Transformer(index, rules, Support.usable(index));
            used = t.usedStandIns;
            for (var e : Collections.list(jar.entries())) {
                String n = e.getName();
                // Signatures would no longer match the changed classes.
                if (e.isDirectory() || n.matches("(?i)META-INF/([^/]+\\.(SF|RSA|DSA|EC)|SIG-[^/]+)")) continue;
                byte[] data;
                try (var in = jar.getInputStream(e)) { data = in.readAllBytes(); }
                if (n.equals("META-INF/MANIFEST.MF")) data = unsignedManifest(data);
                if (n.endsWith(".class") && !n.startsWith("META-INF/") && !n.endsWith("module-info.class")) {
                    try {
                        var r = t.transform(data);
                        for (var f : afterServer(t, n, r.bytes() != null ? r.bytes() : data, r.findings(), lines)) {
                            lines.add(f.kind() + " " + f.where() + " : " + f.what());
                            switch (f.kind()) {
                                case "REWRITE" -> rewritten++;
                                case "SERVER" -> byServer++;
                                case "REFUSED" -> refused++;
                                default -> unresolved++;
                            }
                        }
                        if (r.bytes() != null) data = r.bytes();
                    } catch (RuntimeException ex) {
                        lines.add("ERROR " + n + " : " + ex);
                        unresolved++;
                    }
                }
                entries.put(n, data);
            }
        }
        if (target == null || rewritten == 0 || (refused + unresolved > 0 && !force)) {
            return new Outcome(rewritten, byServer, refused, unresolved, lines, null, rules.userRules(), unusable);
        }

        for (String res : List.of("legacyshim/runtime/Compat.class", "legacyshim-sounds.txt")) {
            try (var in = Converter.class.getClassLoader().getResourceAsStream(res)) {
                if (in == null) throw new IOException("missing " + res);
                entries.put(res, in.readAllBytes());
            }
        }
        for (String standIn : used) entries.putIfAbsent(standIn + ".class", Support.bytes(standIn));
        if (!sounds.isEmpty()) {
            var table = new StringBuilder(new String(entries.get("legacyshim-sounds.txt"), StandardCharsets.UTF_8)).append("\n# user rules\n");
            sounds.forEach((from, to) -> table.append(from).append(' ').append(to).append('\n'));
            entries.put("legacyshim-sounds.txt", table.toString().getBytes(StandardCharsets.UTF_8));
        }
        String hash = Rules.sha256(Files.readAllBytes(source));
        entries.put("META-INF/legacyshim.txt", ("converted locally; do not redistribute without permission\nsource-sha256: " + hash + "\n"
                + rules.sources.stream().map(s -> "rules: " + s + "\n").collect(java.util.stream.Collectors.joining()))
                .getBytes(StandardCharsets.UTF_8));
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            try (var out = new JarOutputStream(Files.newOutputStream(tmp))) {
                for (var e : entries.entrySet()) {
                    out.putNextEntry(new JarEntry(e.getKey()));
                    out.write(e.getValue());
                    out.closeEntry();
                }
            }
            Files.move(tmp, target); // never replaces an existing file
        } finally {
            Files.deleteIfExists(tmp);
        }
        return new Outcome(rewritten, byServer, refused, unresolved, lines, target, rules.userRules(), unusable);
    }

    /**
     * Runs the server's own conversion on the class as it would be loaded and diagnoses the result again.
     * Only a problem that is really gone afterwards is credited to the server; new problems are added.
     */
    private List<Transformer.Finding> afterServer(Transformer t, String path, byte[] bytes, List<Transformer.Finding> before, List<String> lines) {
        if (serverPass == null) return before;
        List<Transformer.Finding> after;
        try {
            after = t.transform(serverPass.process(path, bytes.clone())).findings();
        } catch (Exception | LinkageError e) {
            lines.add("NOTE " + path + " : server conversion not available, nothing credited to it: " + e);
            return before;
        }
        List<Transformer.Finding> out = new ArrayList<>(), left = new ArrayList<>(after);
        for (var f : before) {
            if (f.kind().equals("REWRITE") || after.contains(f)) out.add(f);
            else out.add(new Transformer.Finding("SERVER", f.where(), f.what()));
        }
        left.removeAll(before);
        for (var f : left) {
            if (f.kind().equals("REWRITE")) {
                if (f.what().startsWith(Transformer.NAME_CHECK)) continue;
                // Would need a further rewrite after the server's pass, which a converted jar never gets.
                f = new Transformer.Finding("UNRESOLVED", f.where(), "after server conversion: " + f.what());
            }
            out.add(f);
        }
        return out;
    }

    private static byte[] unsignedManifest(byte[] data) throws IOException {
        Manifest m = new Manifest(new ByteArrayInputStream(data));
        m.getEntries().clear(); // per-entry digests
        var out = new ByteArrayOutputStream();
        m.write(out);
        return out.toByteArray();
    }
}
