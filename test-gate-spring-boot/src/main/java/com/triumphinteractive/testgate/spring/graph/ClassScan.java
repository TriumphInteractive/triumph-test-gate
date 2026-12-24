package com.triumphinteractive.testgate.spring.graph;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** The parts of a class file that matter for routes and views. */
final class ClassScan extends ClassVisitor {

    /**
     * @param values attribute name to {@code String}, {@code Type}, primitive wrapper, {@link EnumValue},
     *               {@link Annotated}, or a list of them
     */
    record Annotated(String type, Map<String, Object> values) {

        List<String> strings(String attribute) {
            List<String> strings = new ArrayList<>();
            Object value = values.get(attribute);
            for (Object element : value instanceof List<?> list ? list : value == null ? List.of() : List.of(value)) {
                strings.add(element instanceof EnumValue constant ? constant.name() : element.toString());
            }
            return strings;
        }
    }

    record EnumValue(String name) {
    }

    /**
     * @param signature    generic signature or {@code null}
     * @param strings      constants and concatenation recipes, see {@link ViewPattern#WILDCARD}
     * @param references   methods that a lambda or method reference calls
     * @param dynamicCalls names of methods that Groovy looks up at run time
     */
    record Method(int access, String name, String descriptor, String signature, List<Annotated> annotations,
                  Set<String> strings, Set<StringFlow.Call> calls, Set<StringFlow.Call> references,
                  Set<String> dynamicCalls) {

        boolean isAnnotated(Set<String> types) {
            return annotations.stream().anyMatch(annotation -> types.contains(annotation.type()));
        }
    }

    String name;
    int access;
    final List<String> supertypes = new ArrayList<>();
    final List<Annotated> annotations = new ArrayList<>();
    final List<Method> methods = new ArrayList<>();
    /** All strings of the class, including the ones in constant fields and in annotations other than mappings. */
    final Set<String> strings = new TreeSet<>();
    final Set<String> instantiated = new TreeSet<>();
    /** Types used as class literals. Dynamic Groovy creates objects through them. */
    final Set<String> typeConstants = new TreeSet<>();

    private ClassScan() {
        super(Opcodes.ASM9);
    }

    static ClassScan of(byte[] bytes) {
        ClassScan scan = new ClassScan();
        new ClassReader(bytes).accept(scan, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return scan;
    }

    boolean groovy() {
        return supertypes.contains("groovy/lang/GroovyObject");
    }

    @Override
    public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
        this.name = name;
        this.access = access;
        if (superName != null) {
            supertypes.add(superName);
        }
        supertypes.addAll(List.of(interfaces));
    }

    @Override
    public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
        return read(descriptor, annotations);
    }

    @Override
    public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
        if (value instanceof String text) {
            strings.add(text);
        }
        return new FieldVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                return read(annotation, new ArrayList<>());
            }
        };
    }

    @Override
    public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                                     String[] exceptions) {
        Method method = new Method(access, name, descriptor, signature, new ArrayList<>(), new TreeSet<>(),
                new LinkedHashSet<>(), new LinkedHashSet<>(), new TreeSet<>());
        methods.add(method);
        return new MethodVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                return read(annotation, method.annotations());
            }

            @Override
            public AnnotationVisitor visitAnnotationDefault() {
                Map<String, Object> value = new LinkedHashMap<>();
                method.annotations().add(new Annotated("", value));
                return new Reader(value, strings);
            }

            @Override
            public void visitLdcInsn(Object value) {
                if (value instanceof String text) {
                    add(text);
                } else if (value instanceof Type type) {
                    typeConstants.add(type.getInternalName());
                }
            }

            @Override
            public void visitTypeInsn(int opcode, String type) {
                if (opcode == Opcodes.NEW) {
                    instantiated.add(type);
                }
            }

            @Override
            public void visitMethodInsn(int opcode, String owner, String called, String desc, boolean isInterface) {
                method.calls().add(new StringFlow.Call(owner, called, desc));
            }

            @Override
            public void visitInvokeDynamicInsn(String called, String desc, Handle bootstrap, Object... arguments) {
                String recipe = StringFlow.concatenation(called, desc, bootstrap, arguments);
                if (recipe != null) {
                    add(recipe);
                }
                for (Object argument : arguments) {
                    if (argument instanceof Handle handle) {
                        method.references().add(
                                new StringFlow.Call(handle.getOwner(), handle.getName(), handle.getDesc()));
                    }
                }
                if (bootstrap.getOwner().startsWith("org/codehaus/groovy/")) {
                    method.dynamicCalls().add(called.equals("init") || arguments.length == 0
                            ? called : arguments[0].toString());
                }
            }

            private void add(String text) {
                method.strings().add(text);
                strings.add(text);
            }
        };
    }

    /** Request mappings contain paths, which often look like view names. */
    private static boolean isMapping(String descriptor) {
        return descriptor.startsWith("Lorg/springframework/web/");
    }

    private AnnotationVisitor read(String descriptor, List<Annotated> target) {
        Map<String, Object> values = new LinkedHashMap<>();
        target.add(new Annotated(Type.getType(descriptor).getInternalName(), values));
        return new Reader(values, isMapping(descriptor) ? new TreeSet<>() : strings);
    }

    /** Collects values into a map; the elements of an array are collected into a list. */
    private final class Reader extends AnnotationVisitor {

        private final Map<String, Object> values;
        private final List<Object> elements;
        private final Set<String> texts;

        Reader(Map<String, Object> values, Set<String> texts) {
            this(values, null, texts);
        }

        private Reader(Map<String, Object> values, List<Object> elements, Set<String> texts) {
            super(Opcodes.ASM9);
            this.values = values;
            this.elements = elements;
            this.texts = texts;
        }

        private void put(String attribute, Object value) {
            if (elements != null) {
                elements.add(value);
            } else {
                values.put(attribute == null ? "value" : attribute, value);
            }
        }

        @Override
        public void visit(String attribute, Object value) {
            if (value instanceof String text) {
                texts.add(text);
            }
            put(attribute, value);
        }

        @Override
        public void visitEnum(String attribute, String descriptor, String value) {
            put(attribute, new EnumValue(value));
        }

        @Override
        public AnnotationVisitor visitAnnotation(String attribute, String descriptor) {
            Map<String, Object> nested = new LinkedHashMap<>();
            put(attribute, new Annotated(Type.getType(descriptor).getInternalName(), nested));
            return new Reader(nested, texts);
        }

        @Override
        public AnnotationVisitor visitArray(String attribute) {
            List<Object> list = new ArrayList<>();
            put(attribute, list);
            return new Reader(null, list, texts);
        }
    }
}
