package com.triumphinteractive.testgate.grails;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** What the adapter reads from compiled classes: strings, injectable properties, tags, and static string fields. */
final class ClassStrings extends ClassVisitor {

    private static final String TAG = "Lgrails/gsp/Tag;";
    private static final String ARTEFACT = "Lgrails/artefact/Artefact;";
    private static final String GROOVY_CALL = "org/codehaus/groovy/vmplugin/v8/IndyInterface";
    /** Libraries that find or render pages. */
    private static final List<String> PAGE_TYPES = List.of("grails/gsp/", "org/grails/gsp/", "org/grails/web/gsp/",
            "grails/web/pages/", "org/grails/web/pages/", "org/grails/web/servlet/view/", "grails/testing/web/",
            "org/springframework/web/servlet/ModelAndView", "org/springframework/web/servlet/View", "groovy/text/");
    /** The names by which a call hands a page to one of them. */
    private static final Set<String> PAGE_ARGUMENTS = Set.of("view", "template", "tmpl", "modelAndView");
    private static final Set<String> TEXT_TYPES = Set.of("java/lang/String", "java/lang/StringBuilder",
            "java/lang/StringBuffer", "java/lang/Appendable", "java/io/StringWriter", "java/text/MessageFormat",
            "java/util/Formatter", "java/util/stream/Collectors");
    /** Methods that put texts together. */
    private static final Set<String> JOINING = Set.of("plus", "concat", "leftShift", "append", "insert", "join",
            "joining", "format", "formatted", "sprintf");

    /** String constants, and the names in Groovy call sites, which are strings as well. */
    final Set<String> strings = new TreeSet<>();
    /** Those of {@link #strings} that are only names of called methods. */
    final Set<String> called = new TreeSet<>();
    /** Those of {@link #strings} that the code continues with something else: parts of a GString or a concatenation. */
    final Set<String> starts = new TreeSet<>();
    /** Properties that Grails can inject by name. */
    final Set<String> properties = new TreeSet<>();
    final Set<String> tags = new TreeSet<>();
    /** Descriptors of the annotations of the class, with their string {@code value} or an empty string. */
    final Map<String, String> annotations = new HashMap<>();
    final Set<String> staticFields = new TreeSet<>();
    private final Map<String, String> staticStrings = new HashMap<>();
    private boolean setsView;
    private boolean usesPageTypes;
    private boolean joins;

    private ClassStrings() {
        super(Opcodes.ASM9);
    }

    static ClassStrings of(byte[] bytes) {
        ClassStrings result = new ClassStrings();
        new ClassReader(bytes).accept(result, ClassReader.SKIP_FRAMES);
        return result;
    }

    /** Several classes read as one, for example an artefact with its closures, base classes, and traits. */
    static ClassStrings merge(List<ClassStrings> parts) {
        ClassStrings merged = new ClassStrings();
        for (ClassStrings part : parts) {
            merged.strings.addAll(part.strings);
            merged.starts.addAll(part.starts);
            merged.joins = merged.joins || part.joinsTexts();
            merged.properties.addAll(part.properties);
            merged.tags.addAll(part.tags);
            merged.staticFields.addAll(part.staticFields);
            part.staticStrings.forEach(merged.staticStrings::putIfAbsent);
        }
        return merged;
    }

    /** Kind of Grails artefact, for example {@code Controller}, or {@code null}. */
    String artefact() {
        return annotations.get(ARTEFACT);
    }

    /** The string that the class assigns to a static field, or {@code null} if it is something else. */
    String staticString(String field) {
        return staticStrings.get(field);
    }

    /** Whether the code names a view or template as an argument or property, or a bean that renders or finds pages. */
    boolean namesPageArgument() {
        return setsView || PAGE_ARGUMENTS.stream().anyMatch(strings::contains)
                || Stream.concat(strings.stream(), properties.stream()).anyMatch(name -> name.startsWith("groovyPage"));
    }

    /**
     * Whether the class uses a library for pages. The traits of Grails give such types to each interceptor and tag
     * library, so for these it says nothing.
     */
    boolean usesPageTypes() {
        return usesPageTypes;
    }

    /**
     * Whether the class puts texts together, so that any of its strings may be continued. A dynamic call of Groovy has
     * the name of the method as a string, with or without a call site table. Some of the names also mean numbers.
     */
    boolean joinsTexts() {
        return joins || JOINING.stream().anyMatch(strings::contains);
    }

    private void addConstant(Object value) {
        if (value instanceof String string) {
            strings.add(string);
            called.remove(string);
        } else if (value instanceof Type type) {
            addType(type.getDescriptor());
        }
    }

    private void addType(String text) {
        usesPageTypes = usesPageTypes || text != null && PAGE_TYPES.stream().anyMatch(text::contains);
    }

    @Override
    public void visit(int version, int access, String name, String signature, String superName, String[] interfaces) {
        addType(superName);
        for (String type : interfaces) {
            addType(type);
        }
    }

    @Override
    public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
        annotations.putIfAbsent(descriptor, "");
        return new Values() {
            @Override
            public void visit(String name, Object value) {
                super.visit(name, value);
                if ("value".equals(name) && value instanceof String string) {
                    annotations.put(descriptor, string);
                }
            }
        };
    }

    @Override
    public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
        addConstant(value);
        addType(descriptor);
        if ((access & Opcodes.ACC_STATIC) != 0) {
            staticFields.add(name);
            if (value instanceof String string) {
                staticStrings.put(name, string);
            }
        } else if ((access & Opcodes.ACC_SYNTHETIC) == 0 && !name.contains("__") && descriptor.startsWith("L")) {
            properties.add(name);
        }
        return new FieldVisitor(Opcodes.ASM9) {
            @Override
            public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                return new Values();
            }
        };
    }

    @Override
    public MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
        boolean instance = (access & Opcodes.ACC_PUBLIC) != 0
                && (access & (Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC)) == 0;
        if (instance && name.length() > 3 && name.startsWith("set") && Type.getArgumentCount(descriptor) == 1) {
            properties.add(GrailsNames.propertyName(name.substring(3)));
        }
        if (instance && (descriptor.startsWith("(Ljava/util/Map;)") || descriptor.startsWith("(Lgroovy/lang/Closure;)")
                || descriptor.startsWith("(Ljava/util/Map;Lgroovy/lang/Closure;)"))) {
            tags.add(name);
        }
        return new Strings(name);
    }

    private class Values extends AnnotationVisitor {

        Values() {
            super(Opcodes.ASM9);
        }

        @Override
        public void visit(String name, Object value) {
            addConstant(value);
        }

        @Override
        public AnnotationVisitor visitAnnotation(String name, String descriptor) {
            return new Values();
        }

        @Override
        public AnnotationVisitor visitArray(String name) {
            return new Values();
        }
    }

    private final class Strings extends MethodVisitor {

        private final String method;
        private String last;
        /** Strings since the last array of strings, which are the fixed parts if a GString follows. */
        private final List<String> parts = new ArrayList<>();

        Strings(String method) {
            super(Opcodes.ASM9);
            this.method = method;
        }

        @Override
        public AnnotationVisitor visitAnnotation(String descriptor, boolean visible) {
            if (TAG.equals(descriptor)) {
                tags.add(method);
            }
            return new Values();
        }

        @Override
        public void visitLdcInsn(Object value) {
            addConstant(value);
            if (value instanceof String string) {
                last = string;
                parts.add(string);
            }
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap, Object... arguments) {
            boolean call = name.equals("invoke") && bootstrap.getOwner().equals(GROOVY_CALL);
            for (Object argument : arguments) {
                if (!call) {
                    addConstant(argument);
                } else if (argument instanceof String method && strings.add(method)) {
                    called.add(method);
                }
            }
            if (bootstrap.getOwner().equals("java/lang/invoke/StringConcatFactory")) {
                joins = true;
                if (arguments.length > 0 && arguments[0] instanceof String recipe) {
                    for (String part : recipe.split("[\u0001\u0002]")) {
                        addConstant(part);
                        starts.add(part);
                    }
                }
            }
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            addType(type);
            if (opcode == Opcodes.ANEWARRAY && type.equals("java/lang/String")) {
                parts.clear();
            }
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            addType(owner);
            if (owner.equals("org/codehaus/groovy/runtime/GStringImpl") && name.equals("<init>")) {
                starts.addAll(parts);
                joins = joins || continuesAValue();
            }
            if (JOINING.contains(name) && (TEXT_TYPES.contains(owner) || owner.endsWith("GroovyMethods"))
                    || owner.equals("java/util/StringJoiner")) {
                joins = true;
            }
            // Statically compiled code calls the setter. What the trait adds to every interceptor does not count.
            if ((name.equals("setView") || name.equals("setModelAndView")) && !owner.endsWith("$Trait$Helper")) {
                setsView = true;
            }
        }

        /** Whether a value in the GString begins the text or follows a slash, and something comes after it. */
        private boolean continuesAValue() {
            boolean mayBeName = false;
            for (int i = 0; i < parts.size(); i++) {
                if (mayBeName && (i + 1 < parts.size() || !parts.get(i).isEmpty())) {
                    return true;
                }
                mayBeName = mayBeName || i == 0 && parts.get(i).isEmpty() || parts.get(i).indexOf('/') >= 0;
            }
            return false;
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            if (opcode == Opcodes.PUTSTATIC) {
                if (method.equals("<clinit>") && last != null) {
                    staticStrings.putIfAbsent(name, last);
                }
                last = null;
            } else if (opcode == Opcodes.PUTFIELD && method.equals("<init>") && properties.contains(name)
                    && (descriptor.equals("Ljava/lang/Object;") || descriptor.equals("Lgroovy/lang/Closure;"))) {
                // A tag closure has an initial value, an injected property has none.
                tags.add(name);
            }
        }
    }
}
