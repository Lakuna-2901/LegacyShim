package legacyshim;

import java.lang.ref.WeakReference;
import java.net.*;
import java.nio.file.*;
import java.util.*;

/** Safety regressions found in 0.3. args: newApiDir pluginClassesDir scratchDir */
public class Regress {
    static int failed;
    static ClassLoader api;
    static Transformer t;
    static Path plug;

    static void check(String name, boolean ok, Object detail) {
        System.out.println((ok ? "PASS " : "FAIL ") + name + (ok ? "" : " : " + detail));
        if (!ok) failed++;
    }
    static byte[] original(String n) throws Exception { return Files.readAllBytes(plug.resolve(n + ".class")); }
    static String report(Transformer.Result r) { return r.findings().toString(); }

    static String run(String n, byte[] b) {
        try {
            Class<?> c = new ClassLoader(api) { Class<?> d() { return defineClass(n, b, 0, b.length); } }.d();
            Class.forName(n, true, c.getClassLoader());
            if (n.equals("SuperLoad")) {
                var k = c.getDeclaredConstructor(); k.setAccessible(true);
                return "returned " + ((ClassLoader) k.newInstance()).loadClass("java.lang.String");
            }
            var m = c.getDeclaredMethod("go"); m.setAccessible(true);
            return "returned " + m.invoke(null);
        } catch (java.lang.reflect.InvocationTargetException e) { return "THROWS " + e.getCause();
        } catch (Throwable e) { return "THROWS " + e; }
    }

    static void unresolvedOnly(String id, String n, String text) throws Exception {
        var r = t.transform(original(n));
        check(id, r.bytes() == null && r.findings().stream().noneMatch(f -> f.kind().equals("REWRITE")) && report(r).contains(text), report(r));
    }

    static Path rules(Path dir, String... nameThenText) throws Exception {
        Files.createDirectories(dir);
        for (int i = 0; i < nameThenText.length; i += 2) Files.writeString(dir.resolve(nameThenText[i]), nameThenText[i + 1]);
        return dir;
    }
    static void rejected(Path tmp, int n, String line, String text) throws Exception {
        String got;
        try { Rules.load(rules(tmp.resolve("bad" + n), "a.rules", "# ok\n" + line + "\n")); got = "accepted"; }
        catch (java.io.IOException e) { got = e.getMessage(); }
        check("R bad rule rejected: " + line, got.contains("a.rules:2") && got.contains(text), got);
    }
    static Path jar(Path p, String... classes) throws Exception {
        try (var o = new java.util.jar.JarOutputStream(Files.newOutputStream(p))) {
            for (String c : classes) { o.putNextEntry(new java.util.jar.JarEntry(c + ".class")); o.write(original(c)); o.closeEntry(); }
        }
        return p;
    }
    static Converter.Outcome scan(Path jar, Path target, Path rules) throws Exception {
        return new Converter(api, "org.bukkit.craftbukkit", (p, b) -> b, rules).convert(jar, target, false);
    }

    /** User rules, 0.3.3 */
    static void userRules(Path tmp) throws Exception {
        rejected(tmp, 1, "clas a b", "expected");
        rejected(tmp, 2, "class org.bukkit.Gone org/bukkit/Fresh", "bad class name");
        rejected(tmp, 3, "class net/minecraft/server/A net/minecraft/server/B", "NMS");
        rejected(tmp, 4, "class java/lang/String org/bukkit/Fresh", "not allowed");
        rejected(tmp, 5, "material org/bukkit/Ids of (I", "descriptor");
        rejected(tmp, 6, "material org/bukkit/Ids of (Ljava/lang/String;)I", "descriptor");
        rejected(tmp, 7, "field org/bukkit/Sound X X", "same");
        String conflict;
        try { Rules.load(rules(tmp.resolve("conflict"), "a.rules", "field org/bukkit/Sound OLDX X", "b.rules", "field org/bukkit/Sound OLDX Y")); conflict = "accepted"; }
        catch (java.io.IOException e) { conflict = e.getMessage(); }
        check("R contradiction between files rejected", conflict.contains("b.rules:1") && conflict.contains("a.rules:1"), conflict);
        check("R only *.rules, BOM and CRLF accepted", Rules.load(rules(tmp.resolve("bom"), "a.rules", "\uFEFFfield org/bukkit/Sound OLDX X\r\n", "note.txt", "junk")).userRules() == 1, "");

        Path gone = jar(tmp.resolve("gone.jar"), "UseGone"), call = jar(tmp.resolve("call.jar"), "CallGone");
        check("R without rules nothing changes", scan(gone, null, rules(tmp.resolve("empty"))).rewritten() == 0, "");
        var good = scan(gone, null, rules(tmp.resolve("good"), "a.rules", "class org/bukkit/Gone org/bukkit/Fresh"));
        check("R class rule applied", good.rewritten() == 3 && good.blocking() == 0 && good.byServer() == 0, good);
        var rt = new Transformer(new ClassIndex(api, ClassLoader.getSystemClassLoader()), Rules.load(tmp.resolve("good")));
        check("R class rule runs", run("UseGone", rt.transform(original("UseGone")).bytes()).equals("returned 7"), "");
        for (String bad : List.of("Missing", "Hidden")) {
            var o = scan(gone, null, rules(tmp.resolve("t" + bad), "a.rules", "class org/bukkit/Gone org/bukkit/" + bad));
            check("R unusable target reported: " + bad, o.rewritten() == 0 && o.unresolved() > 0 && o.unusableRules() == 1, o);
        }
        var itf = scan(call, tmp.resolve("itf-shim.jar"), rules(tmp.resolve("itf"), "a.rules", "class org/bukkit/Gone org/bukkit/FreshItf"));
        check("R class to interface is not a success", itf.unresolved() > 0 && itf.byServer() == 0 && itf.written() == null, itf);
        var abs = scan(gone, null, rules(tmp.resolve("abs"), "a.rules", "class org/bukkit/Gone org/bukkit/FreshAbstract"));
        check("R new on abstract is not a success", abs.unresolved() == 1 && abs.byServer() == 0, abs);
        var ids = scan(jar(tmp.resolve("ids.jar"), "UseIds"), null, rules(tmp.resolve("ids"), "a.rules", "material org/bukkit/Ids of (I)I"));
        check("R material rule applied", ids.rewritten() == 1 && ids.blocking() == 0, ids);

        // The constant and valueOf must agree, and an existing name must stay what it was.
        Path shim = tmp.resolve("sold-shim.jar"); Files.deleteIfExists(shim);
        var so = scan(jar(tmp.resolve("sold.jar"), "SoundOld"), shim, rules(tmp.resolve("snd"), "a.rules", "field org/bukkit/Sound OLDX X\nfield org/bukkit/Sound X OLDX"));
        check("R sound rule converts", so.written() != null, so);
        try (var j = new java.util.jar.JarFile(shim.toFile())) {
            String table = new String(j.getInputStream(j.getEntry("legacyshim-sounds.txt")).readAllBytes(), "UTF-8");
            String meta = new String(j.getInputStream(j.getEntry("META-INF/legacyshim.txt")).readAllBytes(), "UTF-8");
            check("R valueOf table has only the applicable rule", table.contains("\nOLDX X\n") && !table.contains("\nX OLDX\n"), table.substring(table.length() - 60));
            check("R rule file recorded in output", meta.contains("rules: a.rules sha256="), meta);
        }
        var chain = new URLClassLoader(new URL[]{shim.toUri().toURL()}, new ClassLoader(api) {
            @Override protected Class<?> loadClass(String n, boolean r) throws ClassNotFoundException {
                if (n.startsWith("legacyshim.")) throw new ClassNotFoundException(n);
                return super.loadClass(n, r);
            }
            @Override public URL getResource(String n) { return n.startsWith("legacyshim") ? null : super.getResource(n); }
        });
        var go = chain.loadClass("SoundOld").getDeclaredMethod("go"); go.setAccessible(true);
        Object got; try { got = go.invoke(null); } catch (java.lang.reflect.InvocationTargetException e) { got = e.getCause(); }
        check("R converted jar uses the sound rule for both", "X X".equals(got), got);
    }

    static Object call(ClassLoader l, String c, String m, Object... args) throws Exception {
        for (var x : l.loadClass(c).getDeclaredMethods()) if (x.getName().equals(m)) {
            x.setAccessible(true);
            try { return x.invoke(null, args); } catch (java.lang.reflect.InvocationTargetException e) { return e.getCause().getClass().getSimpleName(); }
        }
        return "no method";
    }

    /** Stand-ins, 0.3.5 */
    static void standIns(Path tmp) throws Exception {
        var y = t.transform(original("Yaml"));
        check("Y loadConfiguration(InputStream) reads UTF-8", y.bytes() != null && run("Yaml", y.bytes()).equals("returned \u3042"), report(y));
        check("Y null stream keeps the old exception", run("YamlNull", t.transform(original("YamlNull")).bytes()).contains("IllegalArgumentException"), "");
        unresolvedOnly("Y no other InputStream method adapted", "YamlOther", "loadOther");
        unresolvedOnly("P without a place for the stand-in (javaagent) nothing changes", "Pot", "missing class org/bukkit/potion/Potion");

        Path shim = tmp.resolve("pot-shim.jar"); Files.deleteIfExists(shim);
        var o = scan(jar(tmp.resolve("pot.jar"), "Pot"), shim, null);
        check("P converts without force", o.written() != null && o.blocking() == 0 && o.byServer() == 0, o);
        var l = new URLClassLoader(new URL[]{shim.toUri().toURL()}, api);
        var mat = api.loadClass("org.bukkit.Material"); var type = api.loadClass("org.bukkit.potion.PotionType");
        var make = api.loadClass("org.bukkit.inventory.ItemStack").getConstructor(mat, type);
        java.util.function.BiFunction<String, String, Object> item = (m, p) -> {
            try { return make.newInstance(mat.getField(m).get(null), p == null ? null : type.getField(p).get(null)); } catch (Exception e) { throw new RuntimeException(e); }
        };
        check("P create", "SPLASH_POTIONx2:POISON".equals(call(l, "Pot", "go")), call(l, "Pot", "go"));
        String[][] read = {{"POTION", "POISON", "POISON 1 false false"}, {"POTION", "STRONG_POISON", "POISON 2 false false"}, {"SPLASH_POTION", "LONG_POISON", "POISON 1 true true"},
                {"POTION", "WATER", "null 0 false false"}, {"POTION", "AWKWARD", "null 0 false false"}, {"POTION", null, "null 0 false false"},
                {"LINGERING_POTION", "POISON", "IllegalArgumentException"}, {"STONE", null, "IllegalArgumentException"}};
        for (String[] r : read) { Object got = call(l, "Pot", "read", item.apply(r[0], r[1])); check("P read " + r[0] + " " + r[1], r[2].equals(got), got); }
        for (String[] r : new String[][]{{"POTION", "STRONG_POISON", "SPLASH_POTIONx1:STRONG_POISON"}, {"SPLASH_POTION", "AWKWARD", "POTIONx1:AWKWARD"}}) {
            Object got = call(l, "Pot", "flip", item.apply(r[0], r[1])); check("P apply keeps the variant: " + r[1], r[2].equals(got), got);
        }
        var e = scan(jar(tmp.resolve("poteff.jar"), "PotEffects"), null, null);
        check("P unsupported member stays unresolved", e.unresolved() == 1 && e.byServer() == 0 && e.lines().toString().contains("getEffects"), e);
        Path own = tmp.resolve("own-shim.jar"); Files.deleteIfExists(own);
        var u = scan(jar(tmp.resolve("own.jar"), "PotOwner", "PotUser"), own, null);
        check("P own members naming a renamed class are found", u.blocking() == 0 && u.written() != null, u);
        if (u.written() != null) {
            Object got = call(new URLClassLoader(new URL[]{own.toUri().toURL()}, api), "PotUser", "go");
            check("P own members naming a renamed class run", "POISON".equals(got), got);
        }
        var again = scan(shim, null, null);
        check("P converting again finds nothing", again.rewritten() == 0 && again.blocking() == 0, again);
        var plain = scan(jar(tmp.resolve("ids2.jar"), "SoundOnly"), tmp.resolve("ids2-" + System.nanoTime() + ".jar"), null);
        try (var j = new java.util.jar.JarFile(plain.written().toFile())) { check("P not added to jars that do not need it", j.getEntry("legacyshim/compat/Potion.class") == null, ""); }
        var bare = new URLClassLoader(new URL[0], null);
        check("P not used on a server that lacks what it needs", Support.usable(new ClassIndex(bare)).isEmpty() && !Support.usable(new ClassIndex(api)).isEmpty(), "");
    }

    public static void main(String[] a) throws Exception {
        plug = Path.of(a[1]);
        api = new URLClassLoader(new URL[]{Path.of(a[0]).toUri().toURL()}, Regress.class.getClassLoader());
        var own = new URLClassLoader(new URL[]{plug.toUri().toURL()}, null);
        api.loadClass("org.bukkit.Holder").getField("api").set(null,
                api.loadClass("org.bukkit.Api").getConstructor(int.class, int.class).newInstance(1, 1));
        t = new Transformer(new ClassIndex(api, own, ClassLoader.getSystemClassLoader()), Rules.load(null));

        // S1: a working custom class loader must stay byte-for-byte as it was
        var sl = t.transform(original("SuperLoad"));
        check("S1 super.loadClass untouched", sl.bytes() == null, report(sl));
        check("S1 super.loadClass still works", run("SuperLoad", sl.bytes() == null ? original("SuperLoad") : sl.bytes()).startsWith("returned"), "");
        // S2: same obfuscated name and arguments, different method
        unresolvedOnly("S2 NMS lookalike refused", "NmsSend", "refused (NMS)");
        // S3: no invented nulls, except the documented getShooter contract
        unresolvedOnly("S3 wider return type refused", "ReturnNarrow", "org/bukkit/Api.find");
        var sh = t.transform(original("Shooter"));
        check("S3 getShooter still adapted", sh.bytes() != null && report(sh).contains("REWRITE"), report(sh));
        // S4: the two calls have equal 32-bit hashes
        var out = System.out; var buf = new java.io.ByteArrayOutputStream();
        var co = t.transform(original("Collide"));
        System.setOut(new java.io.PrintStream(buf)); String cr = run("Collide", co.bytes()); System.setOut(out);
        check("S4 colliding hashes call the right methods", cr.equals("returned done") && buf.toString().equals("fAa fBB "), cr + " / " + buf);
        // S5: converting converted code changes nothing further and still runs
        for (String n : List.of("ForName", "Loads", "SoundOnly")) {
            byte[] once = t.transform(original(n)).bytes();
            var twice = t.transform(once);
            String r = run(n, twice.bytes() == null ? once : twice.bytes());
            check("S5 converted once runs: " + n, run(n, once).startsWith("returned"), run(n, once));
            check("S5 second conversion is a no-op: " + n, twice.bytes() == null && twice.findings().isEmpty() && r.startsWith("returned"), report(twice) + r);
        }
        // D1, D2: missing members hidden by a parent constructor or by a static/instance change
        unresolvedOnly("D1 missing no-arg constructor", "CtorMissing", "<init>()V");
        unresolvedOnly("D1 constructor only in parent", "CtorParent", "<init>(Ljava/lang/String;)V");
        unresolvedOnly("D2 static became instance", "StaticGone", "org/bukkit/Api.st");
        // D3: overrides the server no longer calls
        unresolvedOnly("D3 old override reported", "OldTick", "no longer overrides tick(I)V");
        for (String n : List.of("BothTicks", "GoodOverride", "OwnReturn")) {
            var r = t.transform(original(n));
            check("D3 no false alarm: " + n, r.findings().isEmpty(), report(r));
        }
        // D4: missing classes that are only named as a type
        for (String n : List.of("InstanceofGone", "HandlerParamGone")) unresolvedOnly("D4 " + n, n, "missing class org/bukkit/Gone");
        check("D4 no false alarm: generic signature only", t.transform(original("GenericGone")).findings().isEmpty(), "");
        // D5: inherited server methods called through the plugin's own subclass
        var sc = t.transform(original("SubCall"));
        check("D5 adapted through subclass", sc.bytes() != null && run("SubCall", sc.bytes()).equals("returned 3"),
                report(sc) + (sc.bytes() == null ? "" : run("SubCall", sc.bytes())));
        unresolvedOnly("D5 missing through subclass", "SubGone", "SubGone.gone()I");
        // O1: only what really disappears after the server's own pass is credited to the server
        Path one = Path.of(a[2], "static.jar");
        try (var o = new java.util.jar.JarOutputStream(Files.newOutputStream(one))) {
            o.putNextEntry(new java.util.jar.JarEntry("StaticGone.class")); o.write(original("StaticGone")); o.closeEntry();
        }
        Map<String, Converter.ServerPass> passes = new LinkedHashMap<>();
        passes.put("0 1 repaired by server", (p, b) -> original("GenericGone"));
        passes.put("1 0 server changes nothing", (p, b) -> b);
        passes.put("2 1 server leaves other broken calls", (p, b) -> original("Collide"));
        passes.put("1 0 server pass fails", (p, b) -> { throw new IllegalStateException("x"); });
        for (var e : passes.entrySet()) {
            var o = new Converter(api, "org.bukkit.craftbukkit", e.getValue()).convert(one, null, false);
            String[] w = e.getKey().split(" ", 3);
            check("O1 " + w[2], o.unresolved() == Integer.parseInt(w[0]) && o.byServer() == Integer.parseInt(w[1]), o);
        }
        // D6: run-time name checks are reported, and are enough to produce a converted copy
        for (String n : List.of("ForName", "SoundOnly")) {
            var r = t.transform(original(n));
            check("D6 reported: " + n, report(r).contains("run-time name check"), report(r));
        }
        Path src = Path.of(a[2], "sound.jar"), dst = Path.of(a[2], "sound-shim.jar"), again = Path.of(a[2], "sound-shim2.jar");
        for (Path p : List.of(src, dst, again)) Files.deleteIfExists(p);
        try (var o = new java.util.jar.JarOutputStream(Files.newOutputStream(src))) {
            o.putNextEntry(new java.util.jar.JarEntry("SoundOnly.class")); o.write(original("SoundOnly")); o.closeEntry();
        }
        var conv = new Converter(api, "org.bukkit.craftbukkit");
        var o1 = conv.convert(src, dst, false);
        check("D6 converter writes a sound-only jar", o1.written() != null && o1.unresolved() == 0, o1);
        if (o1.written() != null) {
            var o2 = conv.convert(dst, again, false);
            check("S5 converting a converted jar finds nothing", o2.rewritten() == 0 && o2.unresolved() == 0 && o2.written() == null, o2);
        }
        // O2: same map expression as Agent
        var rules = Rules.load(null);
        Map<ClassLoader, Transformer> map = Collections.synchronizedMap(new WeakHashMap<>());
        ClassLoader l = new URLClassLoader(new URL[0]);
        map.computeIfAbsent(l, x -> new Transformer(new ClassIndex(x.getParent(), x, ClassLoader.getSystemClassLoader()), rules));
        var ref = new WeakReference<>(l); l = null;
        for (int i = 0; i < 40 && ref.get() != null; i++) { System.gc(); Thread.sleep(25); }
        check("O2 plugin loader can be collected", ref.get() == null, "still reachable");
        userRules(Path.of(a[2]));
        standIns(Path.of(a[2]));
        System.exit(failed == 0 ? 0 : 1);
    }
}
