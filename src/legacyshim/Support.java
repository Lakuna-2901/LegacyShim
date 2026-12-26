package legacyshim;

import java.io.*;
import java.util.*;
import org.objectweb.asm.*;

/**
 * Stand-ins for removed server classes. They use Bukkit types, so they must live in the plugin's own class loader:
 * only converted jars get them. They are stored as .bin so that no other class loader can pick them up by accident.
 */
final class Support {
    static final String PREFIX = "legacyshim/compat/";
    /** Removed class -> stand-in. */
    private static final Map<String, String> ALL = Map.of("org/bukkit/potion/Potion", PREFIX + "Potion");

    private Support() {}

    static byte[] bytes(String standIn) {
        try (InputStream in = Support.class.getResourceAsStream("/legacyshim-support/" + standIn.substring(PREFIX.length()) + ".bin")) {
            return in == null ? null : in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Stand-ins whose own server calls all exist on this server. */
    static Map<String, String> usable(ClassIndex index) {
        Map<String, String> out = new HashMap<>();
        ALL.forEach((old, standIn) -> {
            byte[] b = bytes(standIn);
            if (b != null && works(b, index)) out.put(old, standIn);
        });
        return out;
    }

    private static boolean works(byte[] standIn, ClassIndex index) {
        boolean[] ok = {true};
        new ClassReader(standIn).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override public MethodVisitor visitMethod(int a, String n, String d, String s, String[] ex) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override public void visitTypeInsn(int op, String t) { if (ClassIndex.isServer(t) && index.get(t) == null) ok[0] = false; }
                    @Override public void visitFieldInsn(int op, String o, String n, String d) {
                        if (ClassIndex.isServer(o) && !index.hasUsableField(o, n, d, op == Opcodes.GETSTATIC || op == Opcodes.PUTSTATIC)) ok[0] = false;
                    }
                    @Override public void visitMethodInsn(int op, String o, String n, String d, boolean itf) {
                        if (!ClassIndex.isServer(o)) return;
                        ClassIndex.Info i = index.get(o);
                        var found = n.equals("<init>") ? index.constructors(o) : index.methods(o, n, new boolean[]{true});
                        if (i == null || i.isInterface() != itf || found.stream().noneMatch(m -> m.desc().equals(d) && m.isStatic() == (op == Opcodes.INVOKESTATIC))) ok[0] = false;
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return ok[0];
    }
}
