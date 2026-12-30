package com.triumphinteractive.testgate.grails;

import com.triumphinteractive.testgate.core.graph.GraphContext;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/** The pages that {@code compileGroovyPages} produced, from its manifest {@code gsp/views.properties}. */
final class CompiledViews {

    private static final String MANIFEST = "gsp/views.properties";
    private static final String KEY_PREFIX = "/WEB-INF/grails-app/views/";
    private static final String CHECKSUM = "SOURCE_CHECKSUM";

    private final Map<String, String> classes = new HashMap<>();
    private final Set<String> pages = new HashSet<>();
    private boolean manifestFound;

    static CompiledViews load(GraphContext context) throws IOException {
        CompiledViews views = new CompiledViews();
        // A project that this one depends on can have pages too. Those of this project come first.
        List<Path> directories = context.layout().mainClassDirs().stream().sorted(Comparator.comparing(
                directory -> !directory.startsWith(context.layout().projectDir()))).toList();
        for (Path directory : directories) {
            Path manifest = directory.resolve(MANIFEST);
            if (Files.isRegularFile(manifest)) {
                views.manifestFound = true;
                Properties properties = new Properties();
                try (InputStream in = Files.newInputStream(manifest)) {
                    properties.load(in);
                } catch (IllegalArgumentException malformed) {
                    // Without the names of the compiled pages, no page can be analyzed.
                    views.manifestFound = false;
                    views.classes.clear();
                    return views;
                }
                for (String key : properties.stringPropertyNames()) {
                    if (key.startsWith(KEY_PREFIX) && key.endsWith(".gsp")) {
                        String page = properties.getProperty(key).replace('.', '/');
                        views.classes.putIfAbsent(key.substring(KEY_PREFIX.length(), key.length() - 4), page);
                        views.pages.add(page);
                    }
                }
            }
        }
        return views;
    }

    boolean manifestFound() {
        return manifestFound;
    }

    /** @return the internal class name, or {@code null} */
    String classOf(String view) {
        return classes.get(view);
    }

    boolean isPage(String internalName) {
        return pages.contains(internalName) || pages.contains(GrailsNames.topLevel(internalName));
    }

    /**
     * SHA-256 of the source that the page was compiled from, or {@code null} if the class does not record it. Grails 8
     * assigns the field in the static initializer, Grails 9 makes it a constant.
     */
    static String sourceChecksum(byte[] page) {
        String[] result = new String[1];
        new ClassReader(page).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public FieldVisitor visitField(int access, String name, String descriptor, String signature, Object value) {
                if (name.equals(CHECKSUM) && value instanceof String checksum) {
                    result[0] = checksum;
                }
                return null;
            }

            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                    String[] exceptions) {
                if (!name.equals("<clinit>")) {
                    return null;
                }
                return new MethodVisitor(Opcodes.ASM9) {
                    private String last;

                    @Override
                    public void visitLdcInsn(Object value) {
                        last = value instanceof String string ? string : last;
                    }

                    @Override
                    public void visitFieldInsn(int opcode, String owner, String field, String fieldDescriptor) {
                        if (opcode == Opcodes.PUTSTATIC && field.equals(CHECKSUM)) {
                            result[0] = last;
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return result[0];
    }
}
