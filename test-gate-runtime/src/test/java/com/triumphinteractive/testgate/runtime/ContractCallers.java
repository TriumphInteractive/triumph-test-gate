package com.triumphinteractive.testgate.runtime;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Interpreter;
import org.objectweb.asm.tree.analysis.Value;

/**
 * Finds in the class files of libraries who asks a contract, and what the method that asks does with the answer.
 *
 * <p><b>What it sees.</b> A call of the contract method, or a reference to it, through the type of the contract or
 * through a subtype of it in the jars. From there the answer is followed inside of the class that asked: as a local
 * variable, through a cast, through a method of the class or of its supertypes and subtypes that returns it, and
 * through a call that takes it and returns a publisher, a future, an optional, or a function. A lambda or a method
 * reference that asks is followed too, as something that asks later, when it is used. Reported are: an answer that is
 * written to a field or put into a collection of {@code java.util} that was read from a field; an answer, or
 * something that asks later, that gets an operator of Reactor that remembers ({@code cache}, {@code share},
 * {@code replay}) or that such a collection computes and stores ({@code computeIfAbsent}, {@code compute},
 * {@code merge}). A function that asks each time it is used may be kept: that keeps no answer.
 *
 * <p><b>What it does not see.</b> An answer that is passed to a method of another class, or returned to one, and kept
 * there; one that is wrapped into another object or put into an array first; an answer that only decides what is kept,
 * as a boolean does; a store behind a method, as the attributes of a session or of an exchange; a call by reflection;
 * and every caller that is not in the jars. So an empty report is no proof that nothing is kept: it says that the
 * classes that ask directly do not keep the answer in the ways above.
 */
final class ContractCallers {

    private static final Set<String> STORING = Set.of("put", "putIfAbsent", "putAll", "add", "addAll", "addFirst",
            "addLast", "offer", "push", "set", "replace");
    private static final Set<String> COMPUTING = Set.of("merge", "compute", "computeIfAbsent", "computeIfPresent");
    /** What a value is: nothing of interest, something that asks a contract when it is used, or an answer. */
    private static final int PLAIN = 0;
    private static final int LATER = 1;
    private static final int ANSWER = 2;
    private static final List<String> CARRIERS = List.of("reactor/core/publisher/", "org/reactivestreams/",
            "java/util/function/", "java/util/concurrent/CompletionStage", "java/util/concurrent/CompletableFuture",
            "java/util/concurrent/Future", "java/util/Optional", "java/util/concurrent/Callable");

    /** A class of the jars. */
    private record Read(String superName, List<String> interfaces, byte[] file) {
    }

    /**
     * A method whose answer is followed: a contract, or a method that returns the answer of one.
     *
     * @param descriptors the descriptors that count
     * @param contract    true for a contract of the list, false for a method that passes an answer on
     * @param gives       {@link #ANSWER} or {@link #LATER}
     * @param entries     the contracts whose answer it is
     */
    private record Source(String type, String name, Set<String> descriptors, boolean contract, int gives,
            Set<String> entries) {
    }

    /**
     * @param missing  the contracts whose type is not in the jars, or does not declare a method of that name that a
     *                 subclass can override
     * @param callers  for each contract the methods that ask it
     * @param keeps    what a method that asked does to keep the answer
     * @param unread   methods that ask and whose code could not be followed
     */
    record Report(Set<String> missing, Map<String, Set<String>> callers, Set<String> keeps, Set<String> unread) {
    }

    private final Map<String, Read> classes = new HashMap<>();

    ContractCallers(List<File> jars) throws IOException {
        for (File jar : jars) {
            try (JarFile file = new JarFile(jar)) {
                for (Enumeration<JarEntry> entries = file.entries(); entries.hasMoreElements();) {
                    JarEntry entry = entries.nextElement();
                    if (!entry.getName().endsWith(".class") || entry.getName().startsWith("META-INF")
                            || entry.getName().endsWith("module-info.class")) {
                        continue;
                    }
                    try (InputStream in = file.getInputStream(entry)) {
                        byte[] bytes = in.readAllBytes();
                        ClassReader reader = new ClassReader(bytes);
                        classes.putIfAbsent(reader.getClassName(),
                                new Read(reader.getSuperName(), List.of(reader.getInterfaces()), bytes));
                    }
                }
            }
        }
    }

    /** The class file of a type of the jars, or null. */
    byte[] file(String type) {
        Read read = classes.get(type);
        return read == null ? null : read.file;
    }

    /** The descriptors of the methods of that name which the type declares and a subclass can override. */
    Set<String> declared(String type, String method) {
        Set<String> descriptors = new TreeSet<>();
        Read read = classes.get(type);
        if (read != null) {
            new ClassReader(read.file).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                        String[] exceptions) {
                    if (name.equals(method)
                            && (access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_FINAL)) == 0) {
                        descriptors.add(descriptor);
                    }
                    return null;
                }
            }, ClassReader.SKIP_CODE);
        }
        return descriptors;
    }

    /** @param contracts entries as {@code Type#method} */
    Report scan(Collection<String> contracts) {
        Set<String> missing = new TreeSet<>();
        Map<String, Set<String>> callers = new TreeMap<>();
        Set<String> keeps = new TreeSet<>();
        Set<String> unread = new TreeSet<>();
        Map<String, List<Source>> sources = new HashMap<>();
        Set<String> names = new HashSet<>();
        for (String contract : contracts) {
            String type = contract.substring(0, contract.indexOf('#'));
            String method = contract.substring(contract.indexOf('#') + 1);
            Set<String> descriptors = declared(type, method);
            if (descriptors.isEmpty()) {
                missing.add(contract);
                continue;
            }
            callers.put(contract, new TreeSet<>());
            sources.computeIfAbsent(method, name -> new ArrayList<>())
                    .add(new Source(type, method, descriptors, true, ANSWER, Set.of(contract)));
            names.add(method);
        }
        // A method that returns an answer is asked like the contract by the classes around it. Until nothing is new.
        Map<String, Integer> passesOn = new HashMap<>();
        while (!names.isEmpty()) {
            Set<String> round = names;
            names = new HashSet<>();
            for (Map.Entry<String, Read> entry : classes.entrySet()) {
                Set<String> asking = asking(entry.getValue().file, round);
                if (asking.isEmpty()) {
                    continue;
                }
                ClassNode node = new ClassNode();
                new ClassReader(entry.getValue().file).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                for (MethodNode method : node.methods) {
                    if (!asking.contains(method.name + method.desc)) {
                        continue;
                    }
                    Flow flow = new Flow(node.name, method, sources);
                    try {
                        new Analyzer<>(flow).analyze(node.name, method);
                    } catch (AnalyzerException | RuntimeException e) {
                        if (!flow.asked.isEmpty()) {
                            unread.add(node.name + "." + method.name + method.desc);
                        }
                        continue;
                    }
                    String caller = node.name + "." + method.name;
                    flow.asked.forEach(contract -> callers.get(contract).add(caller));
                    flow.kept.forEach(what -> keeps.add(caller + " " + what + ", after it asked "
                            + String.join(" and ", flow.asked)));
                    String key = node.name + "." + method.name + method.desc;
                    if (flow.returns > passesOn.getOrDefault(key, PLAIN)) {
                        passesOn.put(key, flow.returns);
                        sources.computeIfAbsent(method.name, name -> new ArrayList<>()).add(new Source(node.name,
                                method.name, Set.of(method.desc), false, flow.returns, Set.copyOf(flow.asked)));
                        names.add(method.name);
                    }
                }
            }
        }
        return new Report(missing, callers, keeps, unread);
    }

    /** Name and descriptor of the methods of a class that call or reference a method with one of the names. */
    private static Set<String> asking(byte[] file, Set<String> names) {
        Set<String> methods = new HashSet<>();
        new ClassReader(file).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String descriptor, String signature,
                    String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String name, String desc, boolean itf) {
                        if (names.contains(name)) {
                            methods.add(method + descriptor);
                        }
                    }

                    @Override
                    public void visitInvokeDynamicInsn(String name, String desc, Handle bootstrap,
                            Object... arguments) {
                        for (Object argument : arguments) {
                            if (argument instanceof Handle handle && names.contains(handle.getName())) {
                                methods.add(method + descriptor);
                            }
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return methods;
    }

    private boolean isA(String type, String supertype) {
        if (type == null) {
            return false;
        }
        if (type.equals(supertype)) {
            return true;
        }
        Read read = classes.get(type);
        if (read == null) {
            return false;
        }
        if (isA(read.superName, supertype)) {
            return true;
        }
        for (String implemented : read.interfaces) {
            if (isA(implemented, supertype)) {
                return true;
            }
        }
        return false;
    }

    private boolean related(String one, String other) {
        return isA(one, other) || isA(other, one);
    }

    /**
     * A value on the stack or in a local variable.
     *
     * @param what  {@link #PLAIN}, {@link #LATER}, or {@link #ANSWER}
     * @param field whether it was read from a field
     */
    private record Followed(BasicValue kind, int what, boolean field) implements Value {

        @Override
        public int getSize() {
            return kind.getSize();
        }
    }

    /** Follows the answers of the sources through one method. */
    private final class Flow extends Interpreter<Followed> {

        private final BasicInterpreter basic = new BasicInterpreter();
        private final String owner;
        private final MethodNode method;
        private final Map<String, List<Source>> sources;
        /** The contracts whose answer this method gets. */
        private final Set<String> asked = new TreeSet<>();
        private final Set<String> kept = new TreeSet<>();
        /** The most that this method returns: {@link #PLAIN}, {@link #LATER}, or {@link #ANSWER}. */
        private int returns;

        Flow(String owner, MethodNode method, Map<String, List<Source>> sources) {
            super(Opcodes.ASM9);
            this.owner = owner;
            this.method = method;
            this.sources = sources;
        }

        private Followed plain(BasicValue kind) {
            return kind == null ? null : new Followed(kind, PLAIN, false);
        }

        /** What a call gives, or what a reference to the method gives when it is used. */
        private int gives(String type, String name, String descriptor) {
            int found = PLAIN;
            for (Source source : sources.getOrDefault(name, List.of())) {
                if (!source.descriptors.contains(descriptor)) {
                    continue;
                }
                boolean matches = source.contract ? isA(type, source.type)
                        // Only inside of the classes around the one that passes it on.
                        : related(type, source.type) && related(owner, source.type)
                                && !(owner.equals(source.type) && name.equals(method.name)
                                        && descriptor.equals(method.desc));
                if (matches) {
                    asked.addAll(source.entries);
                    found = Math.max(found, source.gives);
                }
            }
            return found;
        }

        @Override
        public Followed newValue(Type type) {
            return plain(basic.newValue(type));
        }

        @Override
        public Followed newOperation(AbstractInsnNode insn) throws AnalyzerException {
            BasicValue kind = basic.newOperation(insn);
            return insn.getOpcode() == Opcodes.GETSTATIC ? new Followed(kind, PLAIN, true) : plain(kind);
        }

        @Override
        public Followed copyOperation(AbstractInsnNode insn, Followed value) {
            return value;
        }

        @Override
        public Followed unaryOperation(AbstractInsnNode insn, Followed value) throws AnalyzerException {
            BasicValue kind = basic.unaryOperation(insn, value.kind);
            switch (insn.getOpcode()) {
                case Opcodes.PUTSTATIC:
                    if (value.what == ANSWER) {
                        FieldInsnNode field = (FieldInsnNode) insn;
                        kept.add("writes it to the static field " + field.owner + "." + field.name);
                    }
                    return null;
                case Opcodes.CHECKCAST:
                    return new Followed(kind, value.what, value.field);
                case Opcodes.GETFIELD:
                    return new Followed(kind, PLAIN, true);
                default:
                    return plain(kind);
            }
        }

        @Override
        public Followed binaryOperation(AbstractInsnNode insn, Followed first, Followed second)
                throws AnalyzerException {
            if (insn.getOpcode() == Opcodes.PUTFIELD && second.what == ANSWER) {
                FieldInsnNode field = (FieldInsnNode) insn;
                kept.add("writes it to the field " + field.owner + "." + field.name);
            }
            return plain(basic.binaryOperation(insn, first.kind, second.kind));
        }

        @Override
        public Followed ternaryOperation(AbstractInsnNode insn, Followed first, Followed second, Followed third) {
            return null;
        }

        @Override
        public Followed naryOperation(AbstractInsnNode insn, List<? extends Followed> values)
                throws AnalyzerException {
            BasicValue kind = basic.naryOperation(insn, values.stream().map(Followed::kind).toList());
            int given = values.stream().mapToInt(Followed::what).max().orElse(PLAIN);
            if (insn instanceof InvokeDynamicInsnNode dynamic) {
                if (kind == null || dynamic.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory")) {
                    // A text that names the answer is not the answer.
                    return plain(kind);
                }
                // A lambda that holds an answer has it. One that asks has none yet.
                int what = given;
                for (Object argument : dynamic.bsmArgs) {
                    if (argument instanceof Handle handle
                            && gives(handle.getOwner(), handle.getName(), handle.getDesc()) != PLAIN) {
                        what = Math.max(what, LATER);
                    }
                }
                return new Followed(kind, what, false);
            }
            if (!(insn instanceof MethodInsnNode call)) {
                return plain(kind);
            }
            int called = kind == null ? PLAIN : gives(call.owner, call.name, call.desc);
            if (called != PLAIN) {
                return new Followed(kind, called, false);
            }
            if (given == PLAIN) {
                return plain(kind);
            }
            boolean onObject = call.getOpcode() != Opcodes.INVOKESTATIC;
            if (onObject && values.get(0).what() != PLAIN && call.owner.startsWith("reactor/core/publisher/")
                    && (call.name.startsWith("cache") || call.name.equals("share") || call.name.equals("replay"))) {
                kept.add("makes a publisher of it that remembers, with " + call.name);
            }
            if (onObject && values.get(0).field() && call.owner.startsWith("java/util/")) {
                int stored = values.subList(1, values.size()).stream().mapToInt(Followed::what).max().orElse(PLAIN);
                if (STORING.contains(call.name) && stored == ANSWER
                        || COMPUTING.contains(call.name) && stored != PLAIN) {
                    kept.add("puts it into a collection of a field, with " + call.name);
                }
            }
            Type result = Type.getReturnType(call.desc);
            boolean carried = result.getSort() == Type.OBJECT
                    && CARRIERS.stream().anyMatch(result.getInternalName()::startsWith);
            return kind == null ? null : new Followed(kind, carried ? given : PLAIN, false);
        }

        @Override
        public void returnOperation(AbstractInsnNode insn, Followed value, Followed expected) {
            returns = Math.max(returns, value.what);
        }

        @Override
        public Followed merge(Followed first, Followed second) {
            BasicValue kind = basic.merge(first.kind, second.kind);
            Followed merged = new Followed(kind, Math.max(first.what, second.what), first.field || second.field);
            return merged.equals(first) ? first : merged;
        }
    }
}
