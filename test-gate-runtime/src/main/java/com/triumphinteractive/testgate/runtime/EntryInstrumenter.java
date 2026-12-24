package com.triumphinteractive.testgate.runtime;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** Inserts {@code MethodEntry.hit(id)} at the start of methods. Adds no member and changes no signature. */
final class EntryInstrumenter {

    private static final String TARGET = Type.getInternalName(MethodEntry.class);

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

    /** Methods without an id stay as they are. */
    static byte[] instrument(byte[] classFile, Map<String, Integer> ids) {
        ClassReader reader = new ClassReader(classFile);
        ClassWriter writer = new ClassWriter(reader, 0);
        reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                    String[] exceptions) {
                MethodVisitor visitor = super.visitMethod(access, name, descriptor, signature, exceptions);
                Integer id = ids.get(name + descriptor);
                return id == null ? visitor : new Entry(visitor, id);
            }
        }, 0);
        return writer.toByteArray();
    }

    private static final class Entry extends MethodVisitor {

        private final int id;

        Entry(MethodVisitor next, int id) {
            super(Opcodes.ASM9, next);
            this.id = id;
        }

        @Override
        public void visitCode() {
            super.visitCode();
            if (id <= Short.MAX_VALUE) {
                super.visitIntInsn(Opcodes.SIPUSH, id);
            } else {
                super.visitLdcInsn(id);
            }
            super.visitMethodInsn(Opcodes.INVOKESTATIC, TARGET, "hit", "(I)V", false);
        }

        @Override
        public void visitMaxs(int maxStack, int maxLocals) {
            super.visitMaxs(Math.max(1, maxStack), maxLocals);
        }
    }
}
