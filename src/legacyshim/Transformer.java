package legacyshim;

import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;

/**
 * Core principle: a reference is changed ONLY if it does not resolve against the running server.
 * Anything that cannot be adapted is left untouched (the JVM will throw) and reported.
 */
final class Transformer {
    private static final String COMPAT = "legacyshim/runtime/Compat";
    private static final String YAML = "org/bukkit/configuration/file/YamlConfiguration";
    private static final String MATERIAL = "org/bukkit/Material";
    /** Methods for which rounding a double result up to int matches the old API. */
    private static final Set<String> CEIL = Set.of("getHealth", "getMaxHealth", "getDamage", "getAmount", "getLastDamage");

    /** Prefix of findings whose rewrite only checks a name at run time. */
    static final String NAME_CHECK = "run-time name check: ";

    /** REWRITE: adapted. REFUSED: a candidate exists but adapting could change the meaning. UNRESOLVED: no candidate. */
    record Finding(String kind, String where, String what) {}
    record Result(byte[] bytes, List<Finding> findings) {}

    private final ClassIndex index;
    private final Rules rules;

    /** Removed class -> stand-in that the caller will put next to the plugin's classes. */
    private final Map<String, String> standIns;
    final Set<String> usedStandIns = new TreeSet<>();

    Transformer(ClassIndex index, Rules rules) { this(index, rules, Map.of()); }

    Transformer(ClassIndex index, Rules rules, Map<String, String> standIns) {
        this.index = index;
        this.rules = rules;
        this.standIns = standIns;
    }

    private static boolean server(String internal) {
        return ClassIndex.isServer(internal);
    }

    /** New name of a class, or the same name. */
    private String rename(String name) {
        String to = rules.classes.getOrDefault(name, standIns.get(name));
        if (rules.classes.containsKey(name) && !index.isPublic(to)) return name;
        if (to == null && name.startsWith("org/bukkit/craftbukkit/v")) {
            to = name.replaceFirst("^org/bukkit/craftbukkit/v\\d+_\\d+_R\\d+/", rules.craftBukkit);
        }
        return to == null || to.equals(name) || index.get(name) != null || index.get(to) == null ? name : to;
    }

    private final Remapper names = new Remapper() {
        @Override public String map(String name) { return rename(name); }
    };

    /** The index holds the plugin's own classes as they were; the class being checked already uses the new names. */
    private ClassIndex.Member current(ClassIndex.Member m) {
        if (server(m.owner())) return m;
        return new ClassIndex.Member(m.owner(), m.name(), m.desc().startsWith("(") ? names.mapMethodDesc(m.desc()) : names.mapDesc(m.desc()), m.access());
    }

    private List<ClassIndex.Member> methods(String owner, String name, boolean[] complete) {
        return index.methods(owner, name, complete).stream().map(this::current).toList();
    }

    private List<ClassIndex.Member> constructors(String owner) {
        return index.constructors(owner).stream().map(this::current).toList();
    }

    private boolean hasField(String owner, String name, String desc, boolean[] complete) {
        return index.fields(owner, name, complete).stream().map(this::current).anyMatch(f -> f.desc().equals(desc));
    }

    Result transform(byte[] input) {
        List<Finding> findings = new ArrayList<>();
        ClassReader first = new ClassReader(input);
        // Our own runtime (embedded in converted jars) must never be routed through itself.
        if (first.getClassName().startsWith("legacyshim/")) return new Result(null, findings);

        // Pass 1: class renames and versioned CraftBukkit packages.
        boolean[] renamed = {false};
        ClassWriter remapped = new ClassWriter(0);
        first.accept(new ClassRemapper(remapped, new Remapper() {
            @Override public String map(String name) {
                String to = rename(name);
                if (to.equals(name)) return name;
                renamed[0] = true;
                if (to.startsWith(Support.PREFIX)) usedStandIns.add(to);
                findings.add(new Finding("REWRITE", first.getClassName(), name + " -> " + to));
                return to;
            }
        }), 0);

        ClassReader reader = new ClassReader(remapped.toByteArray());
        int[] maxLocals = {0};
        Set<String> methodNames = new HashSet<>(), declared = new HashSet<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override public MethodVisitor visitMethod(int a, String n, String d, String s, String[] e) {
                methodNames.add(n);
                declared.add(n + d);
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override public void visitMaxs(int stack, int locals) { maxLocals[0] = Math.max(maxLocals[0], locals); }
                };
            }
        }, 0);

        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        Rewrite rewrite = new Rewrite(writer, findings, maxLocals[0], methodNames, declared);
        reader.accept(rewrite, 0);
        missingTypes(reader, findings);
        if (!rules.classTargets.isEmpty()) wrongKind(reader, findings);
        boolean changed = renamed[0] || rewrite.changed;
        return new Result(changed ? writer.toByteArray() : null, findings);
    }

    /**
     * Server classes that no longer exist but are only named as a type (instanceof, parameter, field, catch...).
     * The JVM fails when it reaches them, and Bukkit skips a whole listener if one handler names such a class.
     * Generic signatures and debug tables are harmless and not looked at.
     */
    private void missingTypes(ClassReader reader, List<Finding> findings) {
        Map<String, String> missing = new LinkedHashMap<>();
        String self = reader.getClassName();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            void name(String n, String where) {
                if (n == null) return;
                if (n.startsWith("[")) { type(Type.getType(n), where); return; }
                if (server(n) && index.get(n) == null) missing.putIfAbsent(n, where);
            }
            void type(Type t, String where) {
                if (t.getSort() == Type.ARRAY) type(t.getElementType(), where);
                else if (t.getSort() == Type.OBJECT) name(t.getInternalName(), where);
                else if (t.getSort() == Type.METHOD) {
                    type(t.getReturnType(), where);
                    for (Type a : t.getArgumentTypes()) type(a, where);
                }
            }
            @Override public void visit(int v, int access, String n, String sig, String sup, String[] itf) {
                name(sup, self);
                for (String i : itf) name(i, self);
            }
            @Override public FieldVisitor visitField(int a, String n, String d, String s, Object value) {
                type(Type.getType(d), self + "." + n);
                return null;
            }
            @Override public MethodVisitor visitMethod(int a, String n, String d, String s, String[] ex) {
                String where = self + "#" + n + d;
                type(Type.getMethodType(d), where);
                if (ex != null) for (String e : ex) name(e, where);
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override public void visitTypeInsn(int op, String t) { name(t, where); }
                    @Override public void visitMultiANewArrayInsn(String t, int dims) { name(t, where); }
                    @Override public void visitLdcInsn(Object value) { if (value instanceof Type t) type(t, where); }
                    @Override public void visitTryCatchBlock(Label from, Label to, Label handler, String t) { name(t, where); }
                    @Override public void visitInvokeDynamicInsn(String n, String d, Handle bsm, Object... args) {
                        type(Type.getMethodType(d), where);
                        for (Object o : args) if (o instanceof Type t) type(t, where);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        // Calls into a missing class have already been reported one by one.
        for (Finding f : findings) if (f.what.startsWith("missing class ")) missing.remove(f.what.substring(14));
        missing.forEach((n, where) -> findings.add(new Finding("UNRESOLVED", where, "missing class " + n)));
    }

    /**
     * A class rule may point an old class at an interface or the reverse. Names and descriptors then match, but the
     * JVM fails on first use. Looks at the final names only, so a second look at the same class finds the same.
     */
    private void wrongKind(ClassReader reader, List<Finding> findings) {
        Set<Finding> found = new LinkedHashSet<>();
        String self = reader.getClassName();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            void use(String type, boolean asInterface, String where) {
                ClassIndex.Info i = rules.classTargets.contains(type) ? index.get(type) : null;
                if (i != null && i.isInterface() != asInterface) {
                    found.add(new Finding("UNRESOLVED", where, "class rule target " + type + " is " + (asInterface ? "not an interface" : "an interface")));
                }
            }
            @Override public void visit(int v, int access, String n, String sig, String sup, String[] itf) {
                use(sup, false, self);
                for (String i : itf) use(i, true, self);
                ClassIndex.Info i = rules.classTargets.contains(sup) ? index.get(sup) : null;
                if (i != null && (i.access() & Opcodes.ACC_FINAL) != 0) {
                    found.add(new Finding("UNRESOLVED", self, "class rule target " + sup + " is final and cannot be extended"));
                }
            }
            @Override public MethodVisitor visitMethod(int a, String n, String d, String s, String[] ex) {
                String where = self + "#" + n + d;
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) { use(owner, itf, where); }
                    @Override public void visitTypeInsn(int op, String type) {
                        if (op != Opcodes.NEW || !rules.classTargets.contains(type)) return;
                        ClassIndex.Info i = index.get(type);
                        if (i != null && (i.access() & Opcodes.ACC_ABSTRACT) != 0) {
                            found.add(new Finding("UNRESOLVED", where, "class rule target " + type + " is abstract and cannot be created"));
                        }
                    }
                    @Override public void visitInvokeDynamicInsn(String name, String desc, Handle bsm, Object... args) {
                        for (Object o : args) if (o instanceof Handle h && h.getTag() >= Opcodes.H_INVOKEVIRTUAL) use(h.getOwner(), h.isInterface(), where);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        findings.addAll(found);
    }

    /** How to call an existing member in place of a missing one. */
    private record Plan(int opcode, String owner, String name, String desc, boolean itf) {}

    private final class Rewrite extends ClassVisitor {
        final List<Finding> findings;
        final int tempBase;
        /** Bridge name -> descriptor. */
        final Map<String, String> bridges = new LinkedHashMap<>();
        /** Full identity of the adapted call -> bridge name. */
        final Map<String, String> bridgeNames = new HashMap<>();
        final Set<String> usedNames;
        /** name + descriptor of every method in this class. */
        final Set<String> declared;
        final List<String> parents = new ArrayList<>();
        final List<Runnable> pending = new ArrayList<>();
        boolean changed, isInterface;
        int version;
        String self;

        Rewrite(ClassVisitor cv, List<Finding> findings, int tempBase, Set<String> usedNames, Set<String> declared) {
            super(Opcodes.ASM9, cv);
            this.findings = findings;
            this.tempBase = tempBase;
            this.usedNames = usedNames;
            this.declared = declared;
        }

        @Override public void visit(int v, int access, String name, String sig, String sup, String[] itf) {
            version = v & 0xFFFF;
            self = name;
            if (sup != null) parents.add(sup);
            parents.addAll(Arrays.asList(itf));
            isInterface = (access & Opcodes.ACC_INTERFACE) != 0;
            super.visit(v, access, name, sig, sup, itf);
        }

        @Override public void visitEnd() {
            pending.forEach(Runnable::run);
            super.visitEnd();
        }

        @Override public MethodVisitor visitMethod(int access, String method, String mdesc, String sig, String[] ex) {
            String where = self + "#" + method + mdesc;
            if ((access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) == 0 && !method.startsWith("<")) oldOverride(method, mdesc, where);
            // A bridge from an earlier conversion already checks class names at run time.
            boolean ownBridge = method.startsWith("legacyshim$") && (access & Opcodes.ACC_SYNTHETIC) != 0;
            return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, method, mdesc, sig, ex)) {
                /** The previous call was soundName, i.e. the next valueOf has already been adapted. */
                private boolean soundNameApplied;

                @Override public void visitFieldInsn(int op, String owner, String name, String desc) {
                    if (index.touchesServer(owner)) {
                        boolean[] complete = {true};
                        if (!hasField(owner, name, desc, complete) && complete[0] | index.get(owner) == null) {
                            String to = rules.fields.get(owner + " " + name);
                            if (to != null && index.hasUsableField(owner, to, desc, op == Opcodes.GETSTATIC || op == Opcodes.PUTSTATIC)) {
                                findings.add(new Finding("REWRITE", where, owner + "." + name + " -> " + to));
                                changed = true;
                                name = to;
                            } else {
                                findings.add(new Finding("UNRESOLVED", where, "field " + owner + "." + name + " " + desc));
                            }
                        }
                    }
                    super.visitFieldInsn(op, owner, name, desc);
                }

                @Override public void visitMethodInsn(int op, String owner, String name, String desc, boolean itf) {
                    boolean soundDone = soundNameApplied;
                    soundNameApplied = owner.equals(COMPAT) && name.equals("soundName");
                    // Sound.valueOf("OLD_NAME"), also after Paper has rerouted it.
                    if (!soundDone && op == Opcodes.INVOKESTATIC && name.startsWith("valueOf") && desc.equals("(Ljava/lang/String;)Lorg/bukkit/Sound;")) {
                        super.visitMethodInsn(Opcodes.INVOKESTATIC, COMPAT, "soundName", "(Ljava/lang/String;)Ljava/lang/String;", false);
                        findings.add(new Finding("REWRITE", where, NAME_CHECK + owner + "." + name));
                        changed = true;
                    } else if (!ownBridge && reflective(op, owner, name, desc)) {
                        String b = bridge(op, owner, name, desc, itf, new Plan(op, owner, name, desc, itf), true);
                        if (b != null) {
                            findings.add(new Finding("REWRITE", where, NAME_CHECK + owner + "." + name));
                            super.visitMethodInsn(Opcodes.INVOKESTATIC, self, b, bridges.get(b), isInterface);
                            return;
                        }
                    } else if (checked(owner, name, desc)) {
                        Plan plan = plan(op, owner, name, desc, where);
                        if (plan != null) {
                            if (name.equals("<init>")) {
                                construct(owner, desc, plan);
                                findings.add(new Finding("REWRITE", where, "new " + owner + desc + " -> " + plan.desc));
                                changed = true;
                                return;
                            }
                            String b = op == Opcodes.INVOKESPECIAL ? null : bridge(op, owner, name, desc, itf, plan, false);
                            if (b != null) {
                                findings.add(new Finding("REWRITE", where, owner + "." + name + desc + " -> " + plan.desc));
                                super.visitMethodInsn(Opcodes.INVOKESTATIC, self, b, bridges.get(b), isInterface);
                                return;
                            }
                            findings.add(new Finding("UNRESOLVED", where, "cannot adapt here: " + owner + "." + name + desc));
                        }
                    }
                    super.visitMethodInsn(op, owner, name, desc, itf);
                }

                /** new ItemStack(int, ...): park the arguments in spare locals, convert the id, reload. */
                private void construct(String owner, String desc, Plan plan) {
                    Type[] from = Type.getArgumentTypes(desc), to = Type.getArgumentTypes(plan.desc);
                    int[] slot = new int[from.length];
                    int next = tempBase;
                    for (int i = 0; i < from.length; i++) { slot[i] = next; next += from[i].getSize(); }
                    for (int i = from.length - 1; i >= 0; i--) super.visitVarInsn(from[i].getOpcode(Opcodes.ISTORE), slot[i]);
                    for (int i = 0; i < from.length; i++) {
                        super.visitVarInsn(from[i].getOpcode(Opcodes.ILOAD), slot[i]);
                        convertArgument(mv, from[i], to[i]);
                    }
                    super.visitMethodInsn(Opcodes.INVOKESPECIAL, owner, "<init>", plan.desc, false);
                }

                @Override public void visitInvokeDynamicInsn(String name, String desc, Handle bsm, Object... args) {
                    Object[] copy = args.clone();
                    for (int i = 0; i < copy.length; i++) {
                        if (!(copy[i] instanceof Handle h) || h.getTag() < Opcodes.H_INVOKEVIRTUAL
                                || !checked(h.getOwner(), h.getName(), h.getDesc())) continue;
                        int op = h.getTag() == Opcodes.H_INVOKESTATIC ? Opcodes.INVOKESTATIC
                                : h.getTag() == Opcodes.H_INVOKEINTERFACE ? Opcodes.INVOKEINTERFACE
                                : h.getTag() == Opcodes.H_INVOKEVIRTUAL ? Opcodes.INVOKEVIRTUAL : Opcodes.INVOKESPECIAL;
                        Plan plan = plan(op, h.getOwner(), h.getName(), h.getDesc(), where);
                        if (plan == null) continue;
                        String b = op == Opcodes.INVOKESPECIAL ? null
                                : bridge(op, h.getOwner(), h.getName(), h.getDesc(), h.isInterface(), plan, false);
                        if (b == null) {
                            findings.add(new Finding("UNRESOLVED", where, "method reference " + h.getOwner() + "." + h.getName()));
                            continue;
                        }
                        copy[i] = new Handle(Opcodes.H_INVOKESTATIC, self, b, bridges.get(b), isInterface);
                        findings.add(new Finding("REWRITE", where, "method reference " + h.getOwner() + "." + h.getName()));
                    }
                    super.visitInvokeDynamicInsn(name, desc, bsm, copy);
                }
            };
        }

        /**
         * Class.forName / loadClass, including Paper's reflection proxy.
         * super.loadClass(..) and the protected loadClass(String, boolean) are only legal inside the
         * loader itself, so they cannot be moved into a static bridge and are left alone.
         */
        private boolean reflective(int op, String owner, String name, String desc) {
            if (op == Opcodes.INVOKESPECIAL) return false;
            if (owner.equals("java/lang/ClassLoader") && !desc.equals("(Ljava/lang/String;)Ljava/lang/Class;")) return false;
            boolean target = owner.equals("java/lang/Class") || owner.equals("java/lang/ClassLoader")
                    || owner.startsWith("io/papermc/paper/pluginremap/reflect/");
            return target && (name.equals("forName") || name.equals("loadClass"))
                    && desc.contains("Ljava/lang/String;") && desc.endsWith("Ljava/lang/Class;");
        }

        /** Server members, also when they are called through one of the plugin's own subclasses. */
        private boolean checked(String owner, String name, String desc) {
            return !owner.startsWith("[") && index.touchesServer(owner) && !(owner.equals(self) && declared.contains(name + desc));
        }

        /**
         * A method that used to override a server method but no longer does: the server would silently never call it.
         * Reported only when the plugin does not also implement the present signature.
         */
        private void oldOverride(String name, String desc, String where) {
            // The server cannot ever have declared a method that names one of the plugin's own classes.
            List<Type> types = new ArrayList<>(Arrays.asList(Type.getArgumentTypes(desc)));
            types.add(Type.getReturnType(desc));
            for (Type t : types) {
                if (t.getSort() == Type.ARRAY) t = t.getElementType();
                if (t.getSort() == Type.OBJECT && index.onlyInPlugin(t.getInternalName())) return;
            }
            List<ClassIndex.Member> above = new ArrayList<>();
            for (String p : parents) if (index.touchesServer(p)) above.addAll(methods(p, name, new boolean[]{true}));
            above.removeIf(m -> m.isStatic() || (m.access() & Opcodes.ACC_PRIVATE) != 0);
            if (above.stream().anyMatch(m -> m.desc().equals(desc))) return;
            Set<String> now = new LinkedHashSet<>();
            for (ClassIndex.Member m : above) {
                if (!server(m.owner()) || (m.access() & Opcodes.ACC_FINAL) != 0) continue;
                if (declared.contains(name + m.desc())) return;
                if (argumentsFit(desc, m.desc(), rules.materialArgs.contains(m.owner() + " " + name + " " + desc))) now.add(m.desc());
            }
            if (!now.isEmpty()) {
                findings.add(new Finding("UNRESOLVED", where, "no longer overrides " + name + desc + ", server now has " + String.join(" / ", now)));
            }
        }

        /** Returns null when the reference already works, or when no safe adaptation exists (reported). */
        private Plan plan(int op, String owner, String name, String desc, String where) {
            boolean[] complete = {true};
            boolean wantStatic = op == Opcodes.INVOKESTATIC;
            // Constructors are not inherited: only the class's own ones count.
            List<ClassIndex.Member> named = name.equals("<init>") ? constructors(owner) : methods(owner, name, complete);
            if (named.stream().anyMatch(m -> m.desc().equals(desc) && m.isStatic() == wantStatic)) return null;
            ClassIndex.Info info = index.get(owner);
            if (info == null) {
                findings.add(new Finding("UNRESOLVED", where, "missing class " + owner));
                return null;
            }
            if (!complete[0]) return null; // cannot prove it is missing
            // Obfuscated names are reused for unrelated methods, so a matching name and argument list proves nothing.
            if (owner.startsWith("net/minecraft/")) {
                findings.add(new Finding("REFUSED", where, "refused (NMS): " + owner + "." + name + desc));
                return null;
            }
            Set<String> fits = new LinkedHashSet<>();
            for (ClassIndex.Member m : named) {
                boolean material = rules.materialArgs.contains(owner + " " + name + " " + desc)
                        || rules.materialArgs.contains(m.owner() + " " + name + " " + desc);
                if (m.isStatic() == wantStatic && (m.access() & Opcodes.ACC_PUBLIC) != 0 && fits(owner, name, desc, m.desc(), material)) {
                    fits.add(m.desc());
                }
            }
            if (fits.size() != 1) {
                findings.add(new Finding(fits.isEmpty() ? "UNRESOLVED" : "REFUSED", where, (fits.isEmpty() ? "" : "ambiguous ") + owner + "." + name + desc));
                return null;
            }
            return new Plan(op, owner, name, fits.iterator().next(), info.isInterface());
        }

        private boolean argumentsFit(String oldDesc, String newDesc, boolean material) {
            Type[] a = Type.getArgumentTypes(oldDesc), b = Type.getArgumentTypes(newDesc);
            if (a.length != b.length) return false;
            for (int i = 0; i < a.length; i++) {
                if (a[i].equals(b[i])) continue;
                if (material && materialConversion(a[i], b[i])) continue;
                if (widening(a[i], b[i])) continue;
                if (a[i].getSort() == Type.OBJECT && b[i].getSort() == Type.OBJECT
                        && index.isAssignable(a[i].getInternalName(), b[i].getInternalName())) continue;
                return false;
            }
            return true;
        }

        private boolean fits(String owner, String name, String oldDesc, String newDesc, boolean material) {
            // Same parser; the stream only gets a decoder in front of it.
            if (owner.equals(YAML) && name.equals("loadConfiguration") && oldDesc.startsWith("(Ljava/io/InputStream;)")) {
                return newDesc.equals(oldDesc.replace("java/io/InputStream", "java/io/Reader"));
            }
            if (!argumentsFit(oldDesc, newDesc, material)) return false;
            Type from = Type.getReturnType(newDesc), to = Type.getReturnType(oldDesc);
            if (from.equals(to) || to.equals(Type.VOID_TYPE)) return true;
            if (to.equals(Type.INT_TYPE)) return from.equals(Type.DOUBLE_TYPE) && CEIL.contains(name);
            if (to.getSort() == Type.ARRAY) {
                return to.getElementType().getSort() == Type.OBJECT && to.getDimensions() == 1
                        && from.getSort() == Type.OBJECT && index.isAssignable(from.getInternalName(), "java/util/Collection");
            }
            // Covariant narrowing is free. Widening needs "instance of or null", which hides a value from the
            // plugin, so it is limited to methods whose old contract had that meaning.
            return to.getSort() == Type.OBJECT && from.getSort() == Type.OBJECT
                    && (index.isAssignable(from.getInternalName(), to.getInternalName())
                    || nullWhenOtherType(owner, name, oldDesc) && index.isAssignable(to.getInternalName(), from.getInternalName()));
        }

        /** Projectile.getShooter() used to return LivingEntity, and null for dispensers. */
        private boolean nullWhenOtherType(String owner, String name, String oldDesc) {
            return name.equals("getShooter") && oldDesc.equals("()Lorg/bukkit/entity/LivingEntity;")
                    && index.isAssignable(owner, "org/bukkit/entity/Projectile");
        }

        private String bridge(int op, String owner, String name, String desc, boolean itf, Plan plan, boolean reflect) {
            if (isInterface && version < Opcodes.V1_8) return null;
            boolean isStatic = op == Opcodes.INVOKESTATIC;
            Type[] oldArgs = Type.getArgumentTypes(desc), newArgs = Type.getArgumentTypes(plan.desc);
            List<Type> params = new ArrayList<>();
            if (!isStatic) params.add(Type.getObjectType(owner));
            params.addAll(Arrays.asList(oldArgs));
            Type oldRet = Type.getReturnType(desc), newRet = Type.getReturnType(plan.desc);
            String bdesc = Type.getMethodDescriptor(oldRet, params.toArray(Type[]::new));
            String key = op + " " + owner + "." + name + desc + " " + itf + " " + plan;
            String known = bridgeNames.get(key);
            if (known != null) return known;
            // The hash only makes the name readable and stable; uniqueness comes from usedNames.
            String base = "legacyshim$" + Integer.toHexString((op + owner + name + desc).hashCode()), free = base;
            for (int n = 2; !usedNames.add(free); n++) free = base + "_" + n;
            String bname = free;
            bridgeNames.put(key, bname);
            bridges.put(bname, bdesc);
            changed = true;
            pending.add(() -> {
                MethodVisitor m = cv.visitMethod(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                        bname, bdesc, null, null);
                m.visitCode();
                int slot = 0;
                if (!isStatic) m.visitVarInsn(Opcodes.ALOAD, slot++);
                boolean nameFixed = false;
                for (int i = 0; i < oldArgs.length; i++) {
                    m.visitVarInsn(oldArgs[i].getOpcode(Opcodes.ILOAD), slot);
                    slot += oldArgs[i].getSize();
                    if (reflect && !nameFixed && oldArgs[i].getDescriptor().equals("Ljava/lang/String;")) {
                        m.visitLdcInsn(Type.getObjectType(self));
                        m.visitMethodInsn(Opcodes.INVOKESTATIC, COMPAT, "className",
                                "(Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/String;", false);
                        nameFixed = true;
                    } else {
                        convertArgument(m, oldArgs[i], newArgs[i]);
                    }
                }
                m.visitMethodInsn(op, owner, name, plan.desc, reflect ? itf : plan.itf);
                convertReturn(m, newRet, oldRet);
                m.visitInsn(oldRet.getOpcode(Opcodes.IRETURN));
                m.visitMaxs(0, 0);
                m.visitEnd();
            });
            return bname;
        }

        private boolean materialConversion(Type from, Type to) {
            boolean id = from.getSort() == Type.INT && to.getDescriptor().equals("L" + MATERIAL + ";");
            boolean set = from.getDescriptor().equals("Ljava/util/HashSet;") && to.getDescriptor().equals("Ljava/util/Set;");
            return id || set;
        }

        private boolean widening(Type from, Type to) {
            int f = from.getSort(), t = to.getSort();
            return (f == Type.INT && (t == Type.LONG || t == Type.FLOAT || t == Type.DOUBLE)) || (f == Type.FLOAT && t == Type.DOUBLE);
        }

        private void convertArgument(MethodVisitor m, Type from, Type to) {
            if (from.equals(to)) return;
            if (from.getSort() == Type.INT && to.getDescriptor().equals("L" + MATERIAL + ";")) {
                m.visitLdcInsn(Type.getObjectType(MATERIAL));
                m.visitMethodInsn(Opcodes.INVOKESTATIC, COMPAT, "material", "(ILjava/lang/Class;)Ljava/lang/Object;", false);
                m.visitTypeInsn(Opcodes.CHECKCAST, MATERIAL);
            } else if (from.getDescriptor().equals("Ljava/util/HashSet;") && to.getDescriptor().equals("Ljava/util/Set;")) {
                m.visitLdcInsn(Type.getObjectType(MATERIAL));
                m.visitMethodInsn(Opcodes.INVOKESTATIC, COMPAT, "materials", "(Ljava/util/Set;Ljava/lang/Class;)Ljava/util/Set;", false);
            } else if (from.getDescriptor().equals("Ljava/io/InputStream;") && to.getDescriptor().equals("Ljava/io/Reader;")) {
                m.visitMethodInsn(Opcodes.INVOKESTATIC, COMPAT, "reader", "(Ljava/io/InputStream;)Ljava/io/Reader;", false);
            } else if (widening(from, to)) {
                if (from.getSort() == Type.FLOAT) m.visitInsn(Opcodes.F2D);
                else m.visitInsn(to.getSort() == Type.LONG ? Opcodes.I2L : to.getSort() == Type.FLOAT ? Opcodes.I2F : Opcodes.I2D);
            }
        }

        private void convertReturn(MethodVisitor m, Type from, Type to) {
            if (from.equals(to)) return;
            if (to.equals(Type.VOID_TYPE)) {
                if (!from.equals(Type.VOID_TYPE)) m.visitInsn(from.getSize() == 2 ? Opcodes.POP2 : Opcodes.POP);
            } else if (to.equals(Type.INT_TYPE)) {
                m.visitMethodInsn(Opcodes.INVOKESTATIC, COMPAT, "ceil", "(D)I", false);
            } else if (to.getSort() == Type.ARRAY) {
                m.visitLdcInsn(to.getElementType());
                m.visitMethodInsn(Opcodes.INVOKESTATIC, COMPAT, "toArray",
                        "(Ljava/util/Collection;Ljava/lang/Class;)Ljava/lang/Object;", false);
                m.visitTypeInsn(Opcodes.CHECKCAST, to.getInternalName());
            } else if (!index.isAssignable(from.getInternalName(), to.getInternalName())) {
                m.visitLdcInsn(to);
                m.visitMethodInsn(Opcodes.INVOKESTATIC, COMPAT, "castOrNull",
                        "(Ljava/lang/Object;Ljava/lang/Class;)Ljava/lang/Object;", false);
                m.visitTypeInsn(Opcodes.CHECKCAST, to.getInternalName());
            }
        }
    }
}
