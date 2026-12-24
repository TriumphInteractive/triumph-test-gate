package com.triumphinteractive.testgate.runtime;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

    /**
     * The methods that the JaCoCo agent added to a class. In an interface, it also adds a static initializer if there is
     * none. Nothing else is known to add methods, so that every other difference is reported.
     */
    static Set<String> addedByJacoco(byte[] classFile, byte[] original) {
        List<String> before = methods(original);
        Set<String> added = new HashSet<>();
        for (String method : methods(classFile)) {
            if (method.startsWith("$jacocoInit(") && !before.contains(method)) {
                added.add(method);
            }
        }
        boolean isInterface = (new ClassReader(classFile).getAccess() & Opcodes.ACC_INTERFACE) != 0;
        if (!added.isEmpty() && isInterface && !before.contains("<clinit>()V")) {
            added.add("<clinit>()V");
        }
        return added;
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
