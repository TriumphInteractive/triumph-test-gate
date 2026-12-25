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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
 * variable, through a cast, through a method of the class or of its supertypes and subtypes that returns it, into a
 * method of the class that gets it as an argument, and through a call that takes it and returns a publisher, a
 * future, an optional, or a function. A lambda or a method reference that asks is followed too, as something that asks
 * later, when it is used. One of the class that is handed to a call together with an answer gets the answer as each of
 * its parameters: {@code doOnNext} of a publisher, {@code thenAccept} of a future. Reported are: an answer that is
 * written to a field, or stored in an array, a collection, or an atomic reference of {@code java.util}, a
 * {@code ThreadLocal}, or a {@code VarHandle} that was read from a field; an answer, or something that asks later,
 * that gets an operator of Reactor that remembers ({@code cache}, {@code share}, {@code replay}) or that such an
 * object computes and stores ({@code computeIfAbsent}, {@code updateAndGet}). A function that asks each time it is
 * used may be kept: that keeps no answer.
 *
 * <p>All class files of a multi-release jar are read, also those for a Java version that does not run.
 *
 * <p><b>What it does not see.</b> An answer that is passed to a method of another class, or returned to one, and kept
 * there, also in a cache class of the library and in a function object that is not a lambda or a method reference of
 * the class; one that is wrapped into another object, or put into an array or a collection that is stored later; a
 * store that a method hands out, as {@code cache().put} and the attributes of a session or of an exchange; an answer
 * that only decides what is kept, as a boolean does; a call by reflection; and every caller that is not in the jars.
 * So an empty report is no proof that nothing is kept: it says that the classes that ask directly do not keep the
 * answer in the ways above.
 */
final class ContractCallers {

    /** Types whose objects keep what they are given, if they are read from a field. */
    private static final List<String> STORES = List.of("java/util/", "java/lang/ThreadLocal",
            "java/lang/invoke/VarHandle");
    private static final Set<String> STORING = Set.of("put", "putIfAbsent", "putAll", "putFirst", "putLast", "add",
            "addAll", "addAllAbsent", "addElement", "addFirst", "addIfAbsent", "addLast", "insertElementAt", "offer",
            "offerFirst", "offerLast", "push", "transfer", "tryTransfer", "set", "setElementAt", "setOpaque",
            "setPlain", "setRelease", "setVolatile", "lazySet", "replace", "complete", "obtrudeValue", "getAndSet",
            "getAndSetAcquire", "getAndSetRelease", "compareAndSet", "compareAndExchange",
            "compareAndExchangeAcquire", "compareAndExchangeRelease", "weakCompareAndSet",
            "weakCompareAndSetAcquire", "weakCompareAndSetPlain", "weakCompareAndSetRelease",
            "weakCompareAndSetVolatile");
    private static final Set<String> COMPUTING = Set.of("merge", "compute", "computeIfAbsent", "computeIfPresent",
            "replaceAll", "completeAsync", "updateAndGet", "getAndUpdate", "accumulateAndGet", "getAndAccumulate");
    /** What a value is: nothing of interest, something that asks a contract when it is used, or an answer. */
    private static final int PLAIN = 0;
    private static final int LATER = 1;
    private static final int ANSWER = 2;
    private static final Pattern LAMBDA = Pattern.compile("lambda\\$(.+)\\$\\d+");
    private static final List<String> CARRIERS = List.of("reactor/core/publisher/", "org/reactivestreams/",
            "java/util/function/", "java/util/concurrent/CompletionStage", "java/util/concurrent/CompletableFuture",
            "java/util/concurrent/Future", "java/util/Optional", "java/util/concurrent/Callable");

    /** A class of the jars. */
    private record Read(String superName, List<String> interfaces, byte[] file) {
    }

    /**
     * What a method gets from the methods around it, by the index of the local variable. The parameter that is read
     * from a field matters for a lambda that stores into a captured collection.
     */
    private record Given(Map<Integer, Integer> what, Set<Integer> fields, Set<String> entries) {

        Given() {
            this(new HashMap<>(), new HashSet<>(), new TreeSet<>());
        }

        /** @return whether something is new */
        boolean add(Given more) {
            boolean grown = fields.addAll(more.fields) | entries.addAll(more.entries);
            for (Map.Entry<Integer, Integer> entry : more.what.entrySet()) {
                if (entry.getValue() > what.getOrDefault(entry.getKey(), PLAIN)) {
                    what.put(entry.getKey(), entry.getValue());
                    grown = true;
                }
            }
            return grown;
        }
    }

    /**
     * A lambda or a method reference whose code is a method of the class.
     *
     * @param captured what it holds, for each of its first arguments: the kind of the value
     * @param fields   which of those were read from a field
     */
    private record Function(String owner, String name, String descriptor, boolean isStatic, List<Integer> captured,
            List<Boolean> fields) {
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
     * @param unread   methods that ask, or that get an answer, and whose code could not be followed
     */
    record Report(Set<String> missing, Map<String, Set<String>> callers, Set<String> keeps, Set<String> unread) {
    }

    /** The hierarchy, from the class file for the lowest Java version. */
    private final Map<String, Read> classes = new HashMap<>();
    /** The class files for other Java versions. */
    private final Map<String, List<byte[]>> versions = new HashMap<>();
    private final Map<String, Set<String>> methods = new HashMap<>();

    ContractCallers(List<File> jars) throws IOException {
        List<byte[]> versioned = new ArrayList<>();
        for (File jar : jars) {
            try (JarFile file = new JarFile(jar)) {
                for (Enumeration<JarEntry> entries = file.entries(); entries.hasMoreElements();) {
                    JarEntry entry = entries.nextElement();
                    boolean version = entry.getName().startsWith("META-INF/versions/");
                    if (!entry.getName().endsWith(".class") || entry.getName().startsWith("META-INF") && !version
                            || entry.getName().endsWith("module-info.class")) {
                        continue;
                    }
                    try (InputStream in = file.getInputStream(entry)) {
                        byte[] bytes = in.readAllBytes();
                        if (version) {
                            versioned.add(bytes);
                        } else {
                            add(bytes);
                        }
                    }
                }
            }
        }
        for (byte[] bytes : versioned) {
            if (!add(bytes)) {
                versions.computeIfAbsent(new ClassReader(bytes).getClassName(), name -> new ArrayList<>()).add(bytes);
            }
        }
    }

    private boolean add(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        return classes.putIfAbsent(reader.getClassName(),
                new Read(reader.getSuperName(), List.of(reader.getInterfaces()), bytes)) == null;
    }

    private List<byte[]> files(String type) {
        List<byte[]> files = new ArrayList<>(versions.getOrDefault(type, List.of()));
        files.add(0, classes.get(type).file);
        return files;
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
        // A method that returns an answer is asked like the contract by the classes around it, and one that gets an
        // answer may keep it. Until nothing is new.
        State state = new State(sources);
        Map<String, Source> passesOn = new HashMap<>();
        Map<String, Set<String>> kept = new TreeMap<>();
        Set<String> types = null;
        while (!names.isEmpty() || !state.marked.isEmpty()) {
            Set<String> round = names;
            Set<String> roundTypes = types;
            Map<String, Set<String>> marked = state.marked;
            names = new HashSet<>();
            types = new HashSet<>();
            state.marked = new HashMap<>();
            for (String type : classes.keySet()) {
                // After the first round, only what the classes around a method that passes an answer on do is new.
                boolean around = roundTypes == null || roundTypes.stream().anyMatch(one -> related(type, one));
                if (!around && !marked.containsKey(type)) {
                    continue;
                }
                for (byte[] file : files(type)) {
                    Set<String> asking = around ? asking(file, round) : new HashSet<>();
                    asking.addAll(marked.getOrDefault(type, Set.of()));
                    if (asking.isEmpty()) {
                        continue;
                    }
                    ClassNode node = new ClassNode();
                    new ClassReader(file).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
                    for (MethodNode method : node.methods) {
                        if (!asking.contains(method.name + method.desc)) {
                            continue;
                        }
                        String caller = node.name + "." + method.name;
                        String key = caller + method.desc;
                        Given given = state.given.get(key);
                        Flow flow = new Flow(node.name, method, state, null);
                        Flow withGiven = given == null ? flow : new Flow(node.name, method, state, given);
                        try {
                            new Analyzer<>(flow).analyze(node.name, method);
                            if (given != null) {
                                new Analyzer<>(withGiven).analyze(node.name, method);
                            }
                        } catch (AnalyzerException | RuntimeException e) {
                            unread.add(key);
                            continue;
                        }
                        flow.asked.forEach(contract -> callers.get(contract).add(caller));
                        Matcher lambda = LAMBDA.matcher(method.name);
                        // The number of a lambda differs between versions.
                        String where = lambda.matches() ? node.name + "." + lambda.group(1) : caller;
                        withGiven.kept.forEach(what -> kept.computeIfAbsent(where + " " + what, line -> new TreeSet<>())
                                .addAll(withGiven.entries()));
                        if (withGiven.returns > flow.returns && state.handsBack.add(key)) {
                            names.add(method.name);
                            types.add(node.name);
                        }
                        Source before = passesOn.get(key);
                        int gives = Math.max(flow.returns, before == null ? PLAIN : before.gives);
                        Set<String> entries = new TreeSet<>(flow.asked);
                        if (before != null) {
                            entries.addAll(before.entries);
                        }
                        if (gives != PLAIN && (before == null || gives > before.gives
                                || !before.entries.equals(entries))) {
                            Source source = new Source(node.name, method.name, Set.of(method.desc), false, gives,
                                    entries);
                            List<Source> sameName = sources.computeIfAbsent(method.name, name -> new ArrayList<>());
                            sameName.remove(before);
                            sameName.add(source);
                            passesOn.put(key, source);
                            names.add(method.name);
                            types.add(node.name);
                        }
                    }
                }
            }
        }
        kept.forEach((line, entries) -> keeps.add(line + ", after it asked " + String.join(" and ", entries)));
        return new Report(missing, callers, keeps, unread);
    }

    /** What the rounds of a scan know so far. */
    private static final class State {

        private final Map<String, List<Source>> sources;
        /** For each method of a class what the class hands to it. */
        private final Map<String, Given> given = new HashMap<>();
        /** The methods that return what they are given. */
        private final Set<String> handsBack = new HashSet<>();
        /** By class, the methods that got something new. */
        private Map<String, Set<String>> marked = new HashMap<>();

        State(Map<String, List<Source>> sources) {
            this.sources = sources;
        }
    }

    /** The methods that the type declares, by name and descriptor. */
    private Set<String> methods(String type) {
        return methods.computeIfAbsent(type, name -> {
            Set<String> found = new HashSet<>();
            new ClassReader(classes.get(type).file).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public MethodVisitor visitMethod(int access, String method, String descriptor, String signature,
                        String[] exceptions) {
                    found.add(method + descriptor);
                    return null;
                }
            }, ClassReader.SKIP_CODE);
            return found;
        });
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
     * @param what      {@link #PLAIN}, {@link #LATER}, or {@link #ANSWER}
     * @param field     whether it was read from a field
     * @param functions the lambdas and method references of the class that it may be
     */
    private record Followed(BasicValue kind, int what, boolean field, Set<Function> functions) implements Value {

        Followed(BasicValue kind, int what, boolean field) {
            this(kind, what, field, Set.of());
        }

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
        private final State state;
        private final Given given;
        /** The contracts whose answer this method gets. */
        private final Set<String> asked = new TreeSet<>();
        private final Set<String> kept = new TreeSet<>();
        /** The most that this method returns: {@link #PLAIN}, {@link #LATER}, or {@link #ANSWER}. */
        private int returns;

        /** @param given what the class hands to the method, or null to leave that out */
        Flow(String owner, MethodNode method, State state, Given given) {
            super(Opcodes.ASM9);
            this.owner = owner;
            this.method = method;
            this.state = state;
            this.given = given;
        }

        /** The contracts that the answers in this method come from. */
        private Set<String> entries() {
            Set<String> entries = new TreeSet<>(asked);
            if (given != null) {
                entries.addAll(given.entries);
            }
            return entries;
        }

        /** Tells a method of the class what a call hands to it. */
        private void hand(String type, String name, String descriptor, Map<Integer, Integer> what,
                Set<Integer> fields) {
            if (what.values().stream().allMatch(kind -> kind == PLAIN)) {
                return;
            }
            String declaring = type;
            while (classes.containsKey(declaring) && !methods(declaring).contains(name + descriptor)) {
                declaring = classes.get(declaring).superName;
            }
            if (!classes.containsKey(declaring) || !related(owner, declaring)) {
                return;
            }
            if (state.given.computeIfAbsent(declaring + "." + name + descriptor, key -> new Given())
                    .add(new Given(what, fields, entries()))) {
                state.marked.computeIfAbsent(declaring, key -> new HashSet<>()).add(name + descriptor);
            }
        }

        /** @param withAnswer whether the function is called with an answer */
        private void hand(Function function, boolean withAnswer) {
            Map<Integer, Integer> what = new HashMap<>();
            Set<Integer> fields = new HashSet<>();
            List<Type> types = new ArrayList<>(List.of(Type.getArgumentTypes(function.descriptor)));
            if (!function.isStatic) {
                types.add(0, Type.getObjectType(function.owner));
            }
            int local = 0;
            for (int i = 0; i < types.size(); i++) {
                if (i < function.captured.size()) {
                    what.put(local, function.captured.get(i));
                    if (function.fields.get(i)) {
                        fields.add(local);
                    }
                } else if (withAnswer && types.get(i).getSort() >= Type.ARRAY
                        && !types.get(i).getClassName().matches(".*(Throwable|Exception|Error)")) {
                    what.put(local, ANSWER);
                }
                local += types.get(i).getSize();
            }
            hand(function.owner, function.name, function.descriptor, what, fields);
        }

        @Override
        public Followed newParameterValue(boolean isInstanceMethod, int local, Type type) {
            return given == null ? newValue(type) : new Followed(basic.newValue(type),
                    given.what.getOrDefault(local, PLAIN), given.fields.contains(local));
        }

        private Followed plain(BasicValue kind) {
            return kind == null ? null : new Followed(kind, PLAIN, false);
        }

        /** What a call gives, or what a reference to the method gives when it is used. */
        private int gives(String type, String name, String descriptor) {
            int found = PLAIN;
            for (Source source : state.sources.getOrDefault(name, List.of())) {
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
                    return new Followed(kind, value.what, value.field, value.functions);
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
            if (insn.getOpcode() == Opcodes.AASTORE && first.field && third.what == ANSWER) {
                kept.add("puts it into an array of a field");
            }
            return null;
        }

        @Override
        public Followed naryOperation(AbstractInsnNode insn, List<? extends Followed> values)
                throws AnalyzerException {
            BasicValue kind = basic.naryOperation(insn, values.stream().map(Followed::kind).toList());
            int handed = values.stream().mapToInt(Followed::what).max().orElse(PLAIN);
            if (insn instanceof InvokeDynamicInsnNode dynamic) {
                if (kind == null || dynamic.bsm.getOwner().equals("java/lang/invoke/StringConcatFactory")) {
                    // A text that names the answer is not the answer.
                    return plain(kind);
                }
                // A lambda that holds an answer has it. One that asks has none yet.
                int what = handed;
                Set<Function> functions = new HashSet<>();
                for (Object argument : dynamic.bsmArgs) {
                    if (!(argument instanceof Handle handle)) {
                        continue;
                    }
                    if (gives(handle.getOwner(), handle.getName(), handle.getDesc()) != PLAIN) {
                        what = Math.max(what, LATER);
                    }
                    if (related(owner, handle.getOwner()) && handle.getTag() >= Opcodes.H_INVOKEVIRTUAL
                            && handle.getTag() != Opcodes.H_NEWINVOKESPECIAL) {
                        Function function = new Function(handle.getOwner(), handle.getName(), handle.getDesc(),
                                handle.getTag() == Opcodes.H_INVOKESTATIC,
                                values.stream().map(Followed::what).toList(),
                                values.stream().map(Followed::field).toList());
                        functions.add(function);
                        hand(function, false);
                    }
                }
                return new Followed(kind, what, false, Set.copyOf(functions));
            }
            if (!(insn instanceof MethodInsnNode call)) {
                return plain(kind);
            }
            boolean onObject = call.getOpcode() != Opcodes.INVOKESTATIC;
            for (Followed value : values) {
                if (!value.functions().isEmpty()
                        && values.stream().anyMatch(other -> other != value && other.what() != PLAIN)) {
                    value.functions().forEach(function -> hand(function, true));
                }
            }
            if (handed != PLAIN && related(owner, call.owner) && !call.name.equals("<init>")) {
                Map<Integer, Integer> what = new HashMap<>();
                Set<Integer> fields = new HashSet<>();
                int local = 0;
                for (Followed value : values) {
                    what.put(local, value.what());
                    if (value.field()) {
                        fields.add(local);
                    }
                    local += value.getSize();
                }
                hand(call.owner, call.name, call.desc, what, fields);
            }
            int called = kind == null ? PLAIN : gives(call.owner, call.name, call.desc);
            if (called != PLAIN) {
                return new Followed(kind, called, false);
            }
            if (handed == PLAIN) {
                return plain(kind);
            }
            if (onObject && values.get(0).what() != PLAIN && call.owner.startsWith("reactor/core/publisher/")
                    && (call.name.startsWith("cache") || call.name.equals("share") || call.name.equals("replay"))) {
                kept.add("makes a publisher of it that remembers, with " + call.name);
            }
            if (onObject && values.get(0).field() && STORES.stream().anyMatch(call.owner::startsWith)) {
                int stored = values.subList(1, values.size()).stream().mapToInt(Followed::what).max().orElse(PLAIN);
                if (STORING.contains(call.name) && stored == ANSWER
                        || COMPUTING.contains(call.name) && stored != PLAIN) {
                    kept.add("puts it into " + (call.owner.startsWith("java/util/concurrent/atomic/")
                            || !call.owner.startsWith("java/util/") ? "a reference" : "a collection")
                            + " of a field, with " + call.name);
                }
            }
            Type result = Type.getReturnType(call.desc);
            boolean carried = result.getSort() == Type.OBJECT
                    && CARRIERS.stream().anyMatch(result.getInternalName()::startsWith);
            boolean handedBack = state.handsBack.contains(call.owner + "." + call.name + call.desc);
            return kind == null ? null : new Followed(kind, carried || handedBack ? handed : PLAIN, false);
        }

        @Override
        public void returnOperation(AbstractInsnNode insn, Followed value, Followed expected) {
            returns = Math.max(returns, value.what);
        }

        @Override
        public Followed merge(Followed first, Followed second) {
            BasicValue kind = basic.merge(first.kind, second.kind);
            Set<Function> functions = new HashSet<>(first.functions);
            functions.addAll(second.functions);
            Followed merged = new Followed(kind, Math.max(first.what, second.what), first.field || second.field,
                    Set.copyOf(functions));
            return merged.equals(first) ? first : merged;
        }
    }
}
