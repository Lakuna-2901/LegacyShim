import java.io.*;
import java.util.jar.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;

/** Build helper: copy ASM into the output dir under legacyshim/asm so it cannot clash with the server's ASM. */
public class Relocate {
    public static void main(String[] args) throws IOException {
        Remapper map = new Remapper() {
            @Override public String map(String n) {
                return n.startsWith("org/objectweb/asm/") ? "legacyshim/asm/" + n.substring(18) : n;
            }
        };
        File out = new File(args[1]);
        // first argument: ASM core jar; second: class directory (our classes are rewritten in place)
        try (JarFile jar = new JarFile(args[0])) {
            for (var e : jar.stream().filter(x -> x.getName().startsWith("org/objectweb/asm/")
                    && x.getName().endsWith(".class")).toList()) {
                try (var in = jar.getInputStream(e)) { write(in.readAllBytes(), map, out); }
            }
        }
        for (File f : java.nio.file.Files.walk(new File(out, "legacyshim").toPath()).map(java.nio.file.Path::toFile)
                .filter(x -> x.getName().endsWith(".class") && !x.getPath().contains("legacyshim" + File.separator + "asm")).toList()) {
            try (var in = new FileInputStream(f)) { write(in.readAllBytes(), map, out); }
        }
    }

    private static void write(byte[] bytes, Remapper map, File out) throws IOException {
        ClassReader r = new ClassReader(bytes);
        ClassWriter w = new ClassWriter(0);
        r.accept(new ClassRemapper(w, map), 0);
        File f = new File(out, map.map(r.getClassName()) + ".class");
        f.getParentFile().mkdirs();
        try (var os = new FileOutputStream(f)) { os.write(w.toByteArray()); }
    }
}
