package com.triumphinteractive.testgate.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Inserts {@code MethodEntry.hit(id)} at the start of methods, and around a callback the calls that make it a keep
 * window and that show what it returns. Adds no member and changes no signature.
 */
final class EntryInstrumenter {

    private static final String TARGET = Type.getInternalName(MethodEntry.class);
    private static final String WINDOWS = Type.getInternalName(ContextLoads.class);

    private EntryInstrumenter() {
    }

    static String className(byte[] classFile) {
        return new ClassReader(classFile).getClassName();
    }

    /** Name and descriptor of every method that has code. */
    static List<String> methods(byte[] classFile) {
        List<String> result = new ArrayList<>();
        new ClassReader(classFile).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                    String[] exceptions) {
                if ((access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0) {
                    result.add(name + descriptor);
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return result;
    }

    /**
     * Methods without an id stay as they are.
     *
     * @param callbacks name and descriptor of the methods that {@link Callbacks} has found
     */
    static byte[] instrument(byte[] classFile, Map<String, Integer> ids, Set<String> callbacks) {
        ClassReader reader = new ClassReader(classFile);
        ClassWriter writer = new ClassWriter(reader, 0);
        String className = reader.getClassName().replace('/', '.');
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                    String[] exceptions) {
                MethodVisitor visitor = super.visitMethod(access, name, descriptor, signature, exceptions);
                Integer id = ids.get(name + descriptor);
                return id == null ? visitor
                        : new Entry(visitor, id, callbacks.contains(name + descriptor) ? className + "." + name : null);
            }
        }, 0);
        return writer.toByteArray();
    }

    private static final class Entry extends MethodVisitor {

        private final int id;
        /** The class and the name of the method if it is a callback, for the messages of the recorder; or null. */
        private final String callback;
        private final Label start = new Label();

        Entry(MethodVisitor next, int id, String callback) {
            super(Opcodes.ASM9, next);
            this.id = id;
            this.callback = callback;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            if (callback != null) {
                // Before the hit, which belongs to the window.
                super.visitMethodInsn(Opcodes.INVOKESTATIC, WINDOWS, "callbackStarted", "()V", false);
                super.visitLabel(start);
            }
            if (id <= Short.MAX_VALUE) {
                super.visitIntInsn(Opcodes.SIPUSH, id);
            } else {
                super.visitLdcInsn(id);
            }
            super.visitMethodInsn(Opcodes.INVOKESTATIC, TARGET, "hit", "(I)V", false);
        }

        @Override
        public void visitInsn(int opcode) {
            if (callback != null && opcode == Opcodes.ARETURN) {
                // Only an object can get its value later.
                super.visitInsn(Opcodes.DUP);
                super.visitLdcInsn(callback);
                super.visitMethodInsn(Opcodes.INVOKESTATIC, WINDOWS, "callbackReturned",
                        "(Ljava/lang/Object;Ljava/lang/String;)V", false);
            } else if (callback != null && opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN) {
                super.visitMethodInsn(Opcodes.INVOKESTATIC, WINDOWS, "callbackFinished", "()V", false);
            }
            super.visitInsn(opcode);
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            if (callback != null) {
                // Last, so that the handlers of the method itself see every exception first.
                Label handler = new Label();
                super.visitTryCatchBlock(start, handler, handler, null);
                super.visitLabel(handler);
                super.visitFrame(Opcodes.F_FULL, 0, new Object[0], 1, new Object[] {"java/lang/Throwable"});
                super.visitMethodInsn(Opcodes.INVOKESTATIC, WINDOWS, "callbackFinished", "()V", false);
                super.visitInsn(Opcodes.ATHROW);
            }
            // At a return, the result has a copy and the name on top of it.
            super.visitMaxs(Math.max(1, maxStack) + (callback == null ? 0 : 2), maxLocals);
        }
    }
}
