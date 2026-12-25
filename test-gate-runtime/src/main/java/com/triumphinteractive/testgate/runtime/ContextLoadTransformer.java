package com.triumphinteractive.testgate.runtime;

import java.lang.instrument.ClassFileTransformer;
import java.nio.charset.StandardCharsets;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Puts the calls to {@link ContextLoads} into the methods that {@link Operation} lists, so that the recorder sees each
 * operation when it happens and on the thread that does it. Nothing is visible to the framework: no member is added,
 * and whatever a method throws leaves it as before.
 *
 * <p>Rows without a class find their methods by signature, so that delegates, bean factories, and contexts of other
 * libraries and of the project count too. Other classes have methods with these signatures as well: {@link ContextLoads}
 * tells them apart by the object, or the call does no harm.
 */
final class ContextLoadTransformer implements ClassFileTransformer {

    private static final List<byte[]> CONSTANTS = Stream.of(Operation.values())
            .flatMap(operation -> operation.constants().stream()).distinct().map(ContextLoadTransformer::bytes).toList();
    private static final Set<String> OWNERS = Stream.of(Operation.values()).map(operation -> operation.owner)
            .filter(Objects::nonNull).collect(Collectors.toSet());

    private final Consumer<String> uncertain;
    /** The classes that came here again after they had been loaded, while somebody wants to know. */
    private volatile Set<Class<?>> retransformed;

    ContextLoadTransformer(Consumer<String> uncertain) {
        this.uncertain = uncertain;
    }

    /** @param classes gets every class that comes here again from now on, or null to end that */
    void collectRetransformed(Set<Class<?>> classes) {
        retransformed = classes;
    }

    @Override
    public byte[] transform(ClassLoader loader, String givenName, Class<?> redefined, ProtectionDomain domain,
            byte[] classFile) {
        if (loader == null) {
            return null;
        }
        Set<Class<?>> collected = retransformed;
        if (collected != null && redefined != null) {
            collected.add(redefined);
        }
        String className = givenName;
        try {
            if (className == null) {
                // The caller of defineClass may leave the name out.
                className = EntryInstrumenter.className(classFile);
            }
            if (!OWNERS.contains(className) && !hasConstant(classFile, CONSTANTS)) {
                return null;
            }
            ClassReader reader = new ClassReader(classFile);
            // Without a common superclass lookup, which would load classes: existing frames stay, and ours name no type.
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            Brackets brackets = new Brackets(writer, reader);
            reader.accept(brackets, 0);
            brackets.problems().forEach(uncertain);
            if (!brackets.changed) {
                return null;
            }
            if (!ProjectClassTransformer.seesRecorder(loader)) {
                // The other methods name nothing of a framework, and classes of the JDK have such methods too. A context
                // without brackets is found when a test uses it, and one that is never seen to end counts as kept.
                if (brackets.certain) {
                    uncertain.accept("Class " + className + " was loaded by a class loader that cannot see the recorder");
                }
                return null;
            }
            String binaryName = className.replace('/', '.');
            brackets.observed.forEach(operation -> ContextLoads.observed(operation, loader, binaryName));
            return writer.toByteArray();
        } catch (Throwable e) {
            uncertain.accept("Class " + className + " could not be observed: " + Failures.text(e));
            return null;
        }
    }

    /** The operations that a class file has, with every call that they need: for the tests of the table. */
    static Set<Operation> operations(byte[] classFile) {
        ClassReader reader = new ClassReader(classFile);
        Brackets brackets = new Brackets(null, reader);
        reader.accept(brackets, 0);
        return brackets.observed;
    }

    /**
     * What a class file lacks of the rows that name its class, one text for each: a method for each name of the row,
     * and in it every call that the row needs. A recording with such a class is uncertain, and the tests of the table
     * ask the same question about the supported versions.
     */
    static List<String> problems(byte[] classFile) {
        ClassReader reader = new ClassReader(classFile);
        Brackets brackets = new Brackets(null, reader);
        reader.accept(brackets, 0);
        return brackets.problems();
    }

    /** The calls that a method of a class has of those that the row is told of inside. */
    static Set<Operation.Inside> insideCalls(ClassReader reader, String method, String descriptor, Operation operation) {
        Set<Operation.Inside> found = new HashSet<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String methodDescriptor, String signature,
                    String[] exceptions) {
                if (!name.equals(method) || !methodDescriptor.equals(descriptor)) {
                    return null;
                }
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String called, String calledDescriptor,
                            boolean isInterface) {
                        operation.inside.stream().filter(inside -> inside.matches(owner, called, calledDescriptor))
                                .forEach(found::add);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return found;
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * Whether the constant pool has one of the texts as a whole constant. Every class that the JVM loads comes through
     * here, so this reads only the pool, and of its texts only those of the right length.
     */
    static boolean hasConstant(byte[] classFile, List<byte[]> texts) {
        try {
            int count = unsignedShort(classFile, 8);
            int offset = 10;
            for (int index = 1; index < count; index++) {
                switch (classFile[offset]) {
                    case 1 -> {
                        int length = unsignedShort(classFile, offset + 1);
                        int start = offset + 3;
                        for (byte[] text : texts) {
                            if (text.length == length && Arrays.equals(classFile, start, start + length, text, 0, length)) {
                                return true;
                            }
                        }
                        offset = start + length;
                    }
                    case 7, 8, 16, 19, 20 -> offset += 3;
                    case 15 -> offset += 4;
                    case 3, 4, 9, 10, 11, 12, 17, 18 -> offset += 5;
                    case 5, 6 -> {
                        offset += 9;
                        index++;
                    }
                    default -> {
                        // A kind of constant that came after Java 25: the reader decides.
                        return true;
                    }
                }
            }
            return false;
        } catch (ArrayIndexOutOfBoundsException e) {
            return true;
        }
    }

    private static int unsignedShort(byte[] bytes, int offset) {
        return (bytes[offset] & 0xff) << 8 | bytes[offset + 1] & 0xff;
    }

    private static final class Brackets extends ClassVisitor {

        private final ClassReader reader;
        private final String className;
        /** The rows that have a method here with every call that the row needs. */
        private final Set<Operation> observed = EnumSet.noneOf(Operation.class);
        /** For the rows of this class: the names that have a method, and what these methods lack. */
        private final Set<String> named = new HashSet<>();
        private final List<String> incomplete = new ArrayList<>();
        private boolean changed;
        private boolean certain;

        private Brackets(ClassVisitor next, ClassReader reader) {
            super(Opcodes.ASM9, next);
            this.reader = reader;
            this.className = reader.getClassName();
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                String[] exceptions) {
            MethodVisitor next = super.visitMethod(access, name, descriptor, signature, exceptions);
            if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0) {
                return next;
            }
            for (Operation operation : Operation.values()) {
                if (operation.matches(className, name, descriptor)
                        && ((access & Opcodes.ACC_STATIC) == 0 || needsNoObject(operation))) {
                    Set<Operation.Inside> calls = insideCalls(reader, name, descriptor, operation);
                    List<Operation.Inside> missing = operation.inside.stream()
                            .filter(inside -> inside.required() && !calls.contains(inside)).toList();
                    if (!missing.isEmpty() && operation.owner == null) {
                        // In a row without a class, such a method is another method that has the same signature.
                        continue;
                    }
                    changed = true;
                    certain |= operation.certain;
                    List<String> names = operation.names().stream().filter(pattern -> Operation.like(pattern, name))
                            .map(pattern -> operation + " " + pattern).toList();
                    if (missing.isEmpty()) {
                        observed.add(operation);
                    } else {
                        for (Operation.Inside inside : missing) {
                            incomplete.add("The method " + name + descriptor + " of class " + binaryName()
                                    + " does not call " + inside.name() + inside.descriptor()
                                    + " as the supported versions do: the operation " + operation
                                    + " cannot be observed");
                        }
                    }
                    named.addAll(names);
                    boolean asksInside = operation.start != null && operation.start.asksInside()
                            && calls.containsAll(operation.inside);
                    return new Bracket(next, operation, asksInside, operation + " " + binaryName() + "." + name);
                }
            }
            return next;
        }

        private String binaryName() {
            return className.replace('/', '.');
        }

        private List<String> problems() {
            List<String> result = new ArrayList<>(incomplete);
            for (Operation operation : Operation.values()) {
                for (String pattern : className.equals(operation.owner) ? operation.names() : List.<String>of()) {
                    if (!named.contains(operation + " " + pattern)) {
                        result.add("Class " + binaryName() + " has no method " + pattern + operation.descriptor
                                + " as the supported versions have it: the operation " + operation
                                + " cannot be observed");
                    }
                }
            }
            return result;
        }

        /** Whether the calls of the row need no {@code this}. What a method returns, a static one returns too. */
        private static boolean needsNoObject(Operation operation) {
            return operation.start != null && operation.start.arguments() == 0
                    && operation.finish.arguments() != Operation.Entry.THIS;
        }
    }

    /**
     * Calls at the start, before each return, and in a handler that rethrows whatever leaves the method. The handler
     * covers the whole method and comes last, so the handlers of the method itself see every exception first. An
     * operation without a call at the start has none at a throw either.
     */
    private static final class Bracket extends MethodVisitor {

        private final Operation operation;
        private final boolean asksInside;
        /** The row and the method, for the messages of the recorder. */
        private final String where;
        private final Label start = new Label();

        private Bracket(MethodVisitor next, Operation operation, boolean asksInside, String where) {
            super(Opcodes.ASM9, next);
            this.operation = operation;
            this.asksInside = asksInside;
            this.where = where;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            Operation.Entry entry = operation.start;
            if (entry != null) {
                for (int local = 0; local < entry.arguments(); local++) {
                    super.visitVarInsn(Opcodes.ALOAD, entry.from() + local);
                }
                if (entry.type() != null) {
                    super.visitLdcInsn(entry.type());
                }
                if (entry.asksInside()) {
                    super.visitInsn(asksInside ? Opcodes.ICONST_1 : Opcodes.ICONST_0);
                }
                reportWithPlace(entry);
                super.visitLabel(start);
            }
        }

        @Override
        public void visitInsn(int opcode) {
            Operation.Entry entry = operation.finish;
            if (opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN) {
                if (entry.arguments() == Operation.Entry.RESULT) {
                    // Only an object can get its value later.
                    super.visitInsn(opcode == Opcodes.ARETURN ? Opcodes.DUP : Opcodes.ACONST_NULL);
                } else if (entry.arguments() == Operation.Entry.THIS) {
                    super.visitVarInsn(Opcodes.ALOAD, 0);
                }
                reportWithPlace(entry);
            }
            super.visitInsn(opcode);
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            Operation.Inside inside = operation.inside.stream()
                    .filter(call -> call.matches(owner, name, descriptor)).findFirst().orElse(null);
            if (inside == null) {
                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
            } else if (inside.before()) {
                if (inside.entryDescriptor().startsWith("(L")) {
                    copyCalledObject(Type.getArgumentTypes(descriptor));
                }
                report(inside.entry(), inside.entryDescriptor());
                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
            } else {
                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
                super.visitInsn(Opcodes.DUP);
                report(inside.entry(), inside.entryDescriptor());
            }
        }

        /** Puts the object below the arguments of a call on top of them as well. */
        private void copyCalledObject(Type[] arguments) {
            if (Stream.of(arguments).anyMatch(argument -> argument.getSize() != 1) || arguments.length > 2) {
                throw new IllegalStateException("Operation " + operation + " cannot get the object of a call with "
                        + arguments.length + " arguments");
            }
            switch (arguments.length) {
                case 0 -> super.visitInsn(Opcodes.DUP);
                case 1 -> {
                    super.visitInsn(Opcodes.DUP2);
                    super.visitInsn(Opcodes.POP);
                }
                default -> {
                    super.visitInsn(Opcodes.DUP2_X1);
                    super.visitInsn(Opcodes.POP2);
                    super.visitInsn(Opcodes.DUP_X2);
                }
            }
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            Operation.Entry entry = operation.finish;
            if (operation.start != null) {
                Label handler = new Label();
                super.visitTryCatchBlock(start, handler, handler, null);
                super.visitLabel(handler);
                // Without locals: nothing is known about them at an arbitrary point of the method.
                super.visitFrame(Opcodes.F_FULL, 0, new Object[0], 1, new Object[] {"java/lang/Throwable"});
                if (entry.arguments() == Operation.Entry.RESULT) {
                    super.visitInsn(Opcodes.ACONST_NULL);
                }
                reportWithPlace(entry);
                super.visitInsn(Opcodes.ATHROW);
            }
            super.visitMaxs(maxStack, maxLocals);
        }

        private void reportWithPlace(Operation.Entry entry) {
            super.visitLdcInsn(where);
            report(entry.name(), entry.descriptor());
        }

        private void report(String name, String descriptor) {
            super.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(ContextLoads.class), name, descriptor,
                    false);
        }
    }
}
