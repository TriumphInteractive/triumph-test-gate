package com.triumphinteractive.testgate.grails;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

class ClassStringsTest {

    /** The Java compiler joins the constants of {@code "grails-app/views/" + name + ".gsp"} in one text. */
    @Test
    void theConstantsOfAConcatenationInJavaAreSeparate() {
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "p/Reader", null, "java/lang/Object", null);
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_STATIC, "path",
                "(Ljava/lang/String;)Ljava/lang/String;", null, null);
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitInvokeDynamicInsn("makeConcatWithConstants", "(Ljava/lang/String;)Ljava/lang/String;",
                new Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/StringConcatFactory", "makeConcatWithConstants",
                        "()V", false), "grails-app/views/\u0001.gsp");
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(0, 0);
        writer.visitEnd();
        ClassStrings strings = ClassStrings.of(writer.toByteArray());
        assertEquals(Set.of("grails-app/views/", ".gsp"), strings.starts);
        assertTrue(strings.strings.containsAll(List.of("grails-app/views/", ".gsp")));
    }
}
