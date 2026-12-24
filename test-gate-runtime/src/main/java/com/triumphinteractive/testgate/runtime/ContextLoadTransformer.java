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
 * Brackets the methods through which the Spring TestContext framework gets a context, so that {@link ContextLoads} sees
 * every load, hit, and restart when it happens and on the thread that does it. Nothing is visible to Spring.
 *
 * <p>Methods are found by signature, so that delegates of other libraries and of the project count too. Context loaders
 * have the same signature as delegates; {@link ContextLoads} tells them apart by the object.
 */
final class ContextLoadTransformer implements ClassFileTransformer {

    private static final String CONFIGURATION = "org/springframework/test/context/MergedContextConfiguration";
    private static final String DELEGATE = "org/springframework/test/context/CacheAwareContextLoaderDelegate";
    private static final String MANAGER = "org/springframework/test/context/TestContextManager";
    private static final String LOAD = "(L" + CONFIGURATION + ";)Lorg/springframework/context/ApplicationContext;";
    private static final String CACHED = "(L" + CONFIGURATION + ";)Z";
    private static final List<byte[]> MARKERS =
            List.of(bytes("L" + CONFIGURATION + ";"), bytes("org/springframework/context/"));

    private final Consumer<String> uncertain;

    ContextLoadTransformer(Consumer<String> uncertain) {
        this.uncertain = uncertain;
    }

    @Override
    public byte[] transform(ClassLoader loader, String className, Class<?> redefined, ProtectionDomain domain,
            byte[] classFile) {
        if (loader == null || className == null
                || !className.equals(MANAGER) && MARKERS.stream().noneMatch(marker -> contains(classFile, marker))) {
            return null;
        }
        try {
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
            if (brackets.delegate) {
                ContextLoads.delegateObserved();
            }
            if (brackets.restart) {
                ContextLoads.restartObserved(className.replace('/', '.'));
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
        private boolean delegate;
        private boolean restart;
        private boolean manager;

        private Brackets(ClassVisitor next) {
            super(Opcodes.ASM9, next);
        }

        @Override
        public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
            manager = name.equals(MANAGER);
            delegate = (access & Opcodes.ACC_INTERFACE) == 0 && List.of(interfaces).contains(DELEGATE);
            super.visit(version, access, name, signature, superName, interfaces);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                String[] exceptions) {
            MethodVisitor next = super.visitMethod(access, name, descriptor, signature, exceptions);
            if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE | Opcodes.ACC_STATIC)) != 0) {
                return next;
            }
            if (name.equals("isContextLoaded") && descriptor.equals(CACHED)) {
                delegate = true;
            } else if (name.equals("loadContext") && descriptor.equals(LOAD)) {
                changed = true;
                return new Bracket(next, true);
            } else if ((name.equals("restart") || name.equals("pause")) && descriptor.equals("()V")) {
                changed = true;
                restart |= name.equals("restart");
                return new Bracket(next, false);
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

    /** Calls at the start, before each return, and in a handler that rethrows whatever leaves the method. */
    private static final class Bracket extends MethodVisitor {

        private final boolean load;
        private final Label start = new Label();

        private Bracket(MethodVisitor next, boolean load) {
            super(Opcodes.ASM9, next);
            this.load = load;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            if (load) {
                super.visitVarInsn(Opcodes.ALOAD, 0);
                super.visitVarInsn(Opcodes.ALOAD, 1);
                call(this, "loadStarted", "(Ljava/lang/Object;Ljava/lang/Object;)V");
            } else {
                call(this, "switchStarted", "()V");
            }
            super.visitLabel(start);
        }

        @Override
        public void visitInsn(int opcode) {
            if (opcode == Opcodes.ARETURN) {
                super.visitInsn(Opcodes.DUP);
                call(this, "loadFinished", "(Ljava/lang/Object;)V");
            } else if (opcode == Opcodes.RETURN) {
                call(this, "switchFinished", "()V");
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
            if (load) {
                super.visitInsn(Opcodes.ACONST_NULL);
                call(this, "loadFinished", "(Ljava/lang/Object;)V");
            } else {
                call(this, "switchFinished", "()V");
            }
            super.visitInsn(Opcodes.ATHROW);
            super.visitMaxs(maxStack, maxLocals);
        }
    }

    private static void call(MethodVisitor method, String name, String descriptor) {
        method.visitMethodInsn(Opcodes.INVOKESTATIC, Type.getInternalName(ContextLoads.class), name, descriptor, false);
    }
}
