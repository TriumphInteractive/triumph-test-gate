package com.triumphinteractive.testgate.runtime;

import java.lang.instrument.ClassFileTransformer;
import java.nio.charset.StandardCharsets;
import java.security.ProtectionDomain;
import java.util.List;
import java.util.function.Consumer;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Brackets the methods through which the Spring TestContext framework gets a context, and those through which a bean
 * factory creates what it keeps, so that {@link ContextLoads} sees every load, hit, restart, and late creation when it
 * happens and on the thread that does it. Nothing is visible to Spring.
 *
 * <p>Methods are found by signature, so that delegates and bean factories of other libraries and of the project count
 * too. Context loaders have the same signature as delegates; {@link ContextLoads} tells them apart by the object.
 */
final class ContextLoadTransformer implements ClassFileTransformer {

    private static final String CONFIGURATION = "org/springframework/test/context/MergedContextConfiguration";
    private static final String MANAGER = "org/springframework/test/context/TestContextManager";
    private static final String LOAD = "(L" + CONFIGURATION + ";)Lorg/springframework/context/ApplicationContext;";
    private static final String CREATE_SINGLETON =
            "(Ljava/lang/String;Lorg/springframework/beans/factory/ObjectFactory;)Ljava/lang/Object;";
    private static final String CREATE_OBJECT = "getObjectFromFactoryBean";
    private static final String FACTORY_BEAN = "(Lorg/springframework/beans/factory/FactoryBean;";
    private static final List<byte[]> MARKERS = List.of(bytes("L" + CONFIGURATION + ";"),
            bytes("org/springframework/context/"), bytes(CREATE_SINGLETON), bytes(CREATE_OBJECT));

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
            if (!className.equals(MANAGER) && MARKERS.stream().noneMatch(marker -> contains(classFile, marker))) {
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
                uncertain.accept("Class " + className + " was loaded by a class loader that cannot see the recorder");
                return null;
            }
            String binaryName = className.replace('/', '.');
            if (brackets.load) {
                ContextLoads.loadObserved(loader, binaryName);
            }
            if (brackets.restart) {
                ContextLoads.restartObserved(loader, binaryName);
            }
            if (brackets.creation) {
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

    private static boolean contains(byte[] all, byte[] part) {
        outer:
        for (int start = 0; start <= all.length - part.length; start++) {
            for (int i = 0; i < part.length; i++) {
                if (all[start + i] != part[i]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }

    private static final class Brackets extends ClassVisitor {

        private boolean changed;
        private boolean load;
        private boolean restart;
        private boolean creation;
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
                return new Bracket(next, Kind.LOAD);
            } else if ((name.equals("restart") || name.equals("pause")) && descriptor.equals("()V")) {
                changed = true;
                restart |= name.equals("restart");
                return new Bracket(next, Kind.SWITCH);
            } else if (name.equals("getSingleton") && descriptor.equals(CREATE_SINGLETON)) {
                changed = true;
                creation = true;
                return new Bracket(next, Kind.SINGLETON);
            } else if (name.equals(CREATE_OBJECT) && descriptor.startsWith(FACTORY_BEAN)
                    && descriptor.endsWith(")Ljava/lang/Object;")) {
                changed = true;
                creation = true;
                return new Bracket(next, Kind.OBJECT);
            } else if (manager && name.equals("<init>")) {
                changed = true;
                return new MethodVisitor(Opcodes.ASM9, next) {
                    @Override
                    public void visitInsn(int opcode) {
                        if (opcode == Opcodes.RETURN) {
                            super.visitVarInsn(Opcodes.ALOAD, 0);
                            call(this, "managerCreated", "(Ljava/lang/Object;)V");
                        }
                        super.visitInsn(opcode);
                    }
                };
            }
            return next;
        }
    }

    private enum Kind {
        /** Passes the delegate and the configuration, and at the end the context or null. */
        LOAD("loadStarted", 2, "loadFinished"),
        SWITCH("switchStarted", 0, "switchFinished"),
        /** Passes the bean factory. */
        SINGLETON("creationStarted", 1, "creationFinished"),
        /** Passes the bean factory and the factory bean. */
        OBJECT("creationStarted", 2, "creationFinished");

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

        private String finishDescriptor() {
            return this == LOAD ? "(Ljava/lang/Object;)V" : "()V";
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
            if (opcode == Opcodes.ARETURN || opcode == Opcodes.RETURN) {
                if (kind == Kind.LOAD) {
                    super.visitInsn(Opcodes.DUP);
                }
                call(this, kind.finish, kind.finishDescriptor());
            }
            super.visitInsn(opcode);
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            Label handler = new Label();
            super.visitTryCatchBlock(start, handler, handler, null);
            super.visitLabel(handler);
            // Without locals: nothing is known about them at an arbitrary point of the method.
            super.visitFrame(Opcodes.F_FULL, 0, new Object[0], 1, new Object[] {"java/lang/Throwable"});
            if (kind == Kind.LOAD) {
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
