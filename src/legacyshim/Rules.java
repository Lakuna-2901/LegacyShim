package legacyshim;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import org.objectweb.asm.Type;

/** Data-driven rules. User file lines: "class old new" / "field owner oldName newName" / "material owner name desc". */
final class Rules {
    /** One accepted user line. key identifies what it changes; value is empty for material rules. */
    private record User(String kind, String key, String value, String at) {}

    private static final String SOUND = "org/bukkit/Sound";
    private static final String NAME = "[\\p{L}_$][\\p{L}\\p{N}_$]*";

    /** Internal package of the server's CraftBukkit, with trailing slash. */
    String craftBukkit = "org/bukkit/craftbukkit/";
    final Map<String, String> classes = new HashMap<>();
    /** New names of class rules. Uses of these are checked for class/interface mix-ups. */
    final Set<String> classTargets = new HashSet<>();
    final Map<String, String> fields = new HashMap<>();
    /** Methods whose leading int (or Byte set) argument meant a numeric material id. */
    final Set<String> materialArgs = new HashSet<>();
    /** "name.rules sha256=... rules=N" for every user file, so that a result can be reproduced. */
    final List<String> sources = new ArrayList<>();
    private final Map<String, User> user = new LinkedHashMap<>();

    /** A single file, or every *.rules file of a folder in name order. */
    static List<Path> files(Path path) throws IOException {
        if (!Files.isDirectory(path)) return List.of(path);
        List<Path> out = new ArrayList<>();
        try (var found = Files.newDirectoryStream(path, "*.rules")) {
            for (Path p : found) if (Files.isRegularFile(p)) out.add(p);
        }
        out.sort(Comparator.comparing(p -> p.getFileName().toString()));
        return out;
    }

    static Rules load(Path extra) throws IOException {
        Rules r = new Rules();
        for (String m : List.of("contains (I)Z", "contains (II)Z", "first (I)I", "all (I)Ljava/util/HashMap;", "remove (I)V")) {
            r.materialArgs.add("org/bukkit/inventory/Inventory " + m);
            r.materialArgs.add("org/bukkit/inventory/PlayerInventory " + m);
        }
        for (String d : List.of("(I)V", "(II)V", "(IIS)V", "(IISLjava/lang/Byte;)V")) {
            r.materialArgs.add("org/bukkit/inventory/ItemStack <init> " + d);
        }
        r.materialArgs.add("org/bukkit/World spawnFallingBlock (Lorg/bukkit/Location;IB)Lorg/bukkit/entity/FallingBlock;");
        r.materialArgs.add("org/bukkit/entity/Player sendBlockChange (Lorg/bukkit/Location;IB)V");
        for (String o : List.of("org/bukkit/entity/LivingEntity", "org/bukkit/entity/Player")) {
            r.materialArgs.add(o + " getTargetBlock (Ljava/util/HashSet;I)Lorg/bukkit/block/Block;");
            r.materialArgs.add(o + " getLineOfSight (Ljava/util/HashSet;I)Ljava/util/List;");
            r.materialArgs.add(o + " getLastTwoTargetBlocks (Ljava/util/HashSet;I)Ljava/util/List;");
        }
        try (var in = Rules.class.getResourceAsStream("/legacyshim-sounds.txt")) {
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String[] p = line.trim().split("\\s+");
                if (p.length == 2 && !p[0].startsWith("#")) r.fields.put(SOUND + " " + p[0], p[1]);
            }
        }
        if (extra != null) for (Path file : files(extra)) r.add(file);
        return r;
    }

    /** One bad line rejects everything: a half-applied rule set would be hard to notice. */
    private void add(Path file) throws IOException {
        byte[] raw = Files.readAllBytes(file);
        String text = new String(raw, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        String[] lines = text.split("\n");
        int count = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim(), at = file.getFileName() + ":" + (i + 1);
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] p = line.split("\\s+");
            User u;
            if (p[0].equals("class") && p.length == 3) {
                type(p[1], at);
                type(p[2], at);
                u = new User("class", p[1], p[2], at);
            } else if (p[0].equals("field") && p.length == 4) {
                type(p[1], at);
                if (!p[2].matches(NAME) || !p[3].matches(NAME)) throw bad(at, "bad field name");
                u = new User("field", p[1] + " " + p[2], p[3], at);
            } else if (p[0].equals("material") && p.length == 4) {
                type(p[1], at);
                if (!p[2].equals("<init>") && !p[2].matches(NAME)) throw bad(at, "bad method name");
                if (!numericId(p[3])) throw bad(at, "descriptor needs an int or java/util/HashSet argument: " + p[3]);
                u = new User("material", p[1] + " " + p[2] + " " + p[3], "", at);
            } else {
                throw bad(at, "expected: class old new | field owner old new | material owner method descriptor");
            }
            if (!u.kind.equals("material") && u.value.equals(u.key.substring(u.key.indexOf(' ') + 1))) throw bad(at, "old and new are the same");
            User before = user.putIfAbsent(u.kind + " " + u.key, u);
            if (before != null && !before.value.equals(u.value)) throw bad(at, "contradicts " + before.at);
            switch (u.kind) {
                case "class" -> { classes.put(u.key, u.value); classTargets.add(u.value); }
                case "field" -> fields.put(u.key, u.value);
                default -> materialArgs.add(u.key);
            }
            count++;
        }
        sources.add(file.getFileName() + " sha256=" + sha256(raw) + " rules=" + count);
    }

    private static IOException bad(String at, String why) { return new IOException("rule " + at + " : " + why); }

    private static void type(String name, String at) throws IOException {
        if (!name.matches(NAME + "(/" + NAME + ")*")) throw bad(at, "bad class name (write org/bukkit/Name): " + name);
        // NMS names are reused for unrelated things, so a rename there cannot be checked.
        if (name.startsWith("net/minecraft/")) throw bad(at, "NMS is not supported: " + name);
        if (name.startsWith("java/") || name.startsWith("legacyshim/")) throw bad(at, "not allowed: " + name);
    }

    private static boolean numericId(String desc) {
        if (!desc.matches("\\((\\[*([BCDFIJSZ]|L[^;\\[()]+;))*\\)\\[*([BCDFIJSZV]|L[^;\\[()]+;)")) return false;
        for (Type t : Type.getArgumentTypes(desc)) {
            if (t.equals(Type.INT_TYPE) || t.getDescriptor().equals("Ljava/util/HashSet;")) return true;
        }
        return false;
    }

    static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    int userRules() { return user.size(); }

    /** User rules that can never apply on this server, usually a typing mistake. */
    List<String> unusable(ClassIndex index) {
        List<String> out = new ArrayList<>();
        for (User u : user.values()) {
            if (u.kind.equals("class")) {
                if (!index.isPublic(u.value)) out.add(u.at + " : no public class " + u.value + " on this server");
            } else if (u.kind.equals("field")) {
                String owner = u.key.substring(0, u.key.indexOf(' '));
                if (!index.hasFieldNamed(owner, u.value)) out.add(u.at + " : no field " + owner + "." + u.value + " on this server");
            }
        }
        return out;
    }

    /** User Sound rules for Sound.valueOf, under the same condition as for constants: old is gone, new exists. */
    Map<String, String> sounds(ClassIndex index) {
        Map<String, String> out = new TreeMap<>();
        for (User u : user.values()) {
            if (!u.kind.equals("field") || !u.key.startsWith(SOUND + " ")) continue;
            String old = u.key.substring(SOUND.length() + 1);
            if (!index.hasFieldNamed(SOUND, old) && index.hasFieldNamed(SOUND, u.value)) out.put(old, u.value);
        }
        return out;
    }
}
