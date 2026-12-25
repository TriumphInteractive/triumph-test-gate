package com.triumphinteractive.testgate.runtime;

import java.lang.instrument.ClassFileTransformer;
import java.nio.charset.StandardCharsets;
import java.security.ProtectionDomain;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Stream;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Brackets the methods through which the Spring TestContext framework gets a context, and those through which a bean
 * factory or a context makes what it keeps, so that {@link ContextLoads} sees every load, hit, restart, creation,
 * question about a factory bean, and refresh when it happens and on the thread that does it. Nothing is visible to
 * Spring.
 *
 * <p>Methods are found by signature, so that delegates, bean factories, and contexts of other libraries and of the
 * project count too, also where a class names no type of Spring. Other classes have methods with these signatures as
 * well: {@link ContextLoads} tells them apart by the object, or the call does no harm.
 */
final class ContextLoadTransformer implements ClassFileTransformer {

    private static final String CONFIGURATION = "org/springframework/test/context/MergedContextConfiguration";
    private static final String MANAGER = "org/springframework/test/context/TestContextManager";
    private static final String LOAD = "(L" + CONFIGURATION + ";)Lorg/springframework/context/ApplicationContext;";
    private static final String CREATE_SINGLETON =
            "(Ljava/lang/String;Lorg/springframework/beans/factory/ObjectFactory;)Ljava/lang/Object;";
    private static final String CREATE_OBJECT = "getObjectFromFactoryBean";
    private static final String FACTORY_BEAN = "org/springframework/beans/factory/FactoryBean";
    /** With whatever parameters: for a factory bean that exists, and for one that may have to be created first. */
    private static final String TYPE_OF_OBJECT = "getTypeForFactoryBean";
    private static final String ABOUT_BEAN = "(Ljava/lang/String;)Z";
    /** Of the method that starts a Spring Boot application. */
    private static final String RUN = "([Ljava/lang/String;)Lorg/springframework/context/ConfigurableApplicationContext;";
    /**
     * A class that declares one of the observed methods has its name as a constant. That says too little for a name
     * that every other class has, so there it is the descriptor.
     */
    private static final List<byte[]> CONSTANTS = Stream.of("loadContext", "restart", "pause", "getSingleton",
            CREATE_OBJECT, TYPE_OF_OBJECT, "isSingleton", "isPrototype", "refresh", "destroySingletons", "destroyBeans", RUN)
            .map(ContextLoadTransformer::bytes).toList();

    private final Consumer<String> uncertain;

    ContextLoadTransformer(Consumer<String> uncertain) {
        this.uncertain = uncertain;
    }

    @Override
    public byte[] transform(ClassLoader loader, String givenName, Class<?> redefined, ProtectionDomain domain,
            byte[] classFile) {
        if (loader == null) {
            return null;
        }
        String className = givenName;
        try {
            if (className == null) {
                // The caller of defineClass may leave the name out.
                className = EntryInstrumenter.className(classFile);
            }
            if (!className.equals(MANAGER) && !hasConstant(classFile, CONSTANTS)) {
                return null;
            }
            ClassReader reader = new ClassReader(classFile);
            // Without a common superclass lookup, which would load classes: existing frames stay, and ours name no type.
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            Brackets brackets = new Brackets(writer);
            reader.accept(brackets, 0);
            if (!brackets.changed) {
                return null;
            }
            if (!ProjectClassTransformer.seesRecorder(loader)) {
                // The other methods name no type of Spring, and classes of the JDK have such methods too. A context
                // without brackets is found when a test uses it, and one that is never seen to end counts as kept.
                if (brackets.namesSpring) {
                    uncertain.accept("Class " + className + " was loaded by a class loader that cannot see the recorder");
                }
                return null;
            }
            String binaryName = className.replace('/', '.');
            if (brackets.load) {
                ContextLoads.loadObserved(loader, binaryName);
            }
            if (brackets.switches) {
                ContextLoads.switchObserved(loader, binaryName);
            }
            if (brackets.keeps) {
                ContextLoads.creationObserved(loader, binaryName);
            }
            return writer.toByteArray();
        } catch (Throwable e) {
            uncertain.accept("Class " + className + " could not be observed: " + e);
            return null;
        }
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

    /** Whether a method with this name and descriptor asks a factory bean for its object. Its parameters vary. */
    static boolean asksFactoryBean(String name, String descriptor) {
        return name.equals(CREATE_OBJECT) && descriptor.startsWith("(L" + FACTORY_BEAN + ";")
                && descriptor.endsWith(")Ljava/lang/Object;");
    }

    /** Whether a method with this name and descriptor finds out what the object of a factory bean is. */
    static boolean asksTypeOfObject(String name, String descriptor) {
        return name.equals(TYPE_OF_OBJECT) && descriptor.contains("Lorg/springframework/");
    }

    private static final class Brackets extends ClassVisitor {

        private boolean changed;
        private boolean load;
        private boolean switches;
        private boolean keeps;
        /** A method with such a signature is one of Spring, so its class must be able to call the recorder. */
        private boolean namesSpring;
        private boolean manager;

        private Brackets(ClassVisitor next) {
            super(Opcodes.ASM9, next);
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            manager = name.equals(MANAGER);
            super.visit(version, access, name, signature, superName, interfaces);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                String[] exceptions) {
            MethodVisitor next = super.visitMethod(access, name, descriptor, signature, exceptions);
            if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE | Opcodes.ACC_STATIC)) != 0) {
                return next;
            }
            if (name.equals("loadContext") && descriptor.equals(LOAD)) {
                changed = true;
                load = true;
                namesSpring = true;
                return new Bracket(next, Kind.LOAD);
            } else if ((name.equals("restart") || name.equals("pause")) && descriptor.equals("()V")) {
                changed = true;
                switches = true;
                return new Bracket(next, Kind.SWITCH);
            } else if (name.equals("getSingleton") && descriptor.equals(CREATE_SINGLETON)
                    || asksTypeOfObject(name, descriptor)) {
                changed = true;
                keeps = true;
                namesSpring = true;
                return new Bracket(next, Kind.KEEP);
            } else if (asksFactoryBean(name, descriptor)) {
                changed = true;
                keeps = true;
                namesSpring = true;
                return new Bracket(next, Kind.OBJECT);
            } else if ((name.equals("isSingleton") || name.equals("isPrototype")) && descriptor.equals(ABOUT_BEAN)) {
                changed = true;
                keeps = true;
                return new Bracket(next, Kind.QUESTION);
            } else if (name.equals("refresh") && descriptor.equals("()V")) {
                changed = true;
                return new Bracket(next, Kind.REFRESH);
            } else if (name.equals("run") && descriptor.equals(RUN)) {
                changed = true;
                namesSpring = true;
                return new Bracket(next, Kind.RUN);
            } else if ((name.equals("destroySingletons") || name.equals("destroyBeans")) && descriptor.equals("()V")) {
                changed = true;
                return new After(next, "destroyed");
            } else if (manager && name.equals("<init>")) {
                changed = true;
                namesSpring = true;
                return new After(next, "managerCreated");
            }
            return next;
        }
    }

    /** Calls with the object when the method returns, and not when it throws. */
    private static final class After extends MethodVisitor {

        private final String call;

        private After(MethodVisitor next, String call) {
            super(Opcodes.ASM9, next);
            this.call = call;
        }

        @Override
        public void visitInsn(int opcode) {
            if (opcode == Opcodes.RETURN) {
                super.visitVarInsn(Opcodes.ALOAD, 0);
                call(this, call, "(Ljava/lang/Object;)V");
            }
            super.visitInsn(opcode);
        }
    }

    private enum Kind {
        /** Passes the delegate and the configuration, and at the end the context or null. */
        LOAD("loadStarted", 2, "loadFinished"),
        SWITCH("switchStarted", 0, "switchFinished"),
        /** Passes the bean factory. */
        KEEP("keepStarted", 1, "keepFinished"),
        /** Passes the bean factory, and what Spring finds out inside about the object: whether it will keep it. */
        OBJECT("objectStarted", 1, "keepFinished"),
        /** Passes the object, which is a bean factory or something else. */
        QUESTION("questionStarted", 1, "keepFinished"),
        /** Passes the object, which is a context or something else. */
        REFRESH("refreshStarted", 1, "keepFinished"),
        /** Passes the application, and at the end the context or null. */
        RUN("keepStarted", 1, "runFinished");

        private final String start;
        /** How many of the first local variables, beginning with {@code this}, the start gets. */
        private final int arguments;
        private final String finish;

        Kind(String start, int arguments, String finish) {
            this.start = start;
            this.arguments = arguments;
            this.finish = finish;
        }

        private String startDescriptor() {
            return "(" + "Ljava/lang/Object;".repeat(arguments) + ")V";
        }

        /** Whether the finish gets what the method returns. */
        private boolean passesResult() {
            return this == LOAD || this == RUN;
        }

        private String finishDescriptor() {
            return passesResult() ? "(Ljava/lang/Object;)V" : "()V";
        }
    }

    /** Calls at the start, before each return, and in a handler that rethrows whatever leaves the method. */
    private static final class Bracket extends MethodVisitor {

        private final Kind kind;
        private final Label start = new Label();

        private Bracket(MethodVisitor next, Kind kind) {
            super(Opcodes.ASM9, next);
            this.kind = kind;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            for (int local = 0; local < kind.arguments; local++) {
                super.visitVarInsn(Opcodes.ALOAD, local);
            }
            call(this, kind.start, kind.startDescriptor());
            super.visitLabel(start);
        }

        @Override
        public void visitInsn(int opcode) {
            if (opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN) {
                if (kind.passesResult()) {
                    super.visitInsn(Opcodes.DUP);
                }
                call(this, kind.finish, kind.finishDescriptor());
            }
            super.visitInsn(opcode);
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
            if (kind == Kind.OBJECT && (name.equals("containsSingleton") && descriptor.equals("(Ljava/lang/String;)Z")
                    || name.equals("isSingleton") && descriptor.equals("()Z") && owner.equals(FACTORY_BEAN))) {
                super.visitInsn(Opcodes.DUP);
                call(this, "objectKept", "(Z)V");
            }
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            Label handler = new Label();
            super.visitTryCatchBlock(start, handler, handler, null);
            super.visitLabel(handler);
            // Without locals: nothing is known about them at an arbitrary point of the method.
            super.visitFrame(Opcodes.F_FULL, 0, new Object[0], 1, new Object[] {"java/lang/Throwable"});
            if (kind.passesResult()) {
                super.visitInsn(Opcodes.ACONST_NULL);
            }
            call(this, kind.finish, kind.finishDescriptor());
            super.visitInsn(Opcodes.ATHROW);
            super.visitMaxs(maxStack, maxLocals);
        }
    }

    private static void call(MethodVisitor method, String name, String descriptor) {
        method.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(ContextLoads.class), name, descriptor, false);
    }
}
