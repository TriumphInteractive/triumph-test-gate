package com.triumphinteractive.testgate.grails;

import com.triumphinteractive.testgate.core.graph.GraphContext;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * The pages that {@code compileGroovyPages} produced for the project and for the Grails plugins of the build that it uses,
 * from its manifests {@code gsp/views.properties}.
 */
final class CompiledViews {

    private static final String MANIFEST = "gsp/views.properties";
    private static final String KEY_PREFIX = "/WEB-INF/grails-app/views/";
    private static final String CHECKSUM = "SOURCE_CHECKSUM";

    private final Map<String, Set<String>> classes = new HashMap<>();
    private final Map<String, Set<String>> classesOfPlugins = new HashMap<>();
    private final Set<String> pages = new HashSet<>();
    private boolean manifestFound;

    static CompiledViews load(GraphContext context) throws IOException {
        CompiledViews views = new CompiledViews();
        for (Path directory : context.layout().mainClassDirs()) {
            Path manifest = directory.resolve(MANIFEST);
            if (Files.isRegularFile(manifest)) {
                boolean own = !context.layout().dependencyClassDirs().contains(directory);
                views.manifestFound |= own;
                Properties properties = new Properties();
                try (InputStream in = Files.newInputStream(manifest)) {
                    properties.load(in);
                } catch (IllegalArgumentException malformed) {
                    // Without the names of the compiled pages, no page can be analyzed.
                    views.manifestFound = false;
                    views.classes.clear();
                    views.classesOfPlugins.clear();
                    return views;
                }
                for (String key : properties.stringPropertyNames()) {
                    if (key.startsWith(KEY_PREFIX) && key.endsWith(".gsp")) {
                        String page = properties.getProperty(key).replace('.', '/');
                        String view = key.substring(KEY_PREFIX.length(), key.length() - 4);
                        // A plugin can have a page of the same name, which says nothing about the one of this project.
                        Map<String, Set<String>> mappings = own ? views.classes : views.classesOfPlugins;
                        mappings.computeIfAbsent(view, name -> new TreeSet<>()).add(page);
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

    /** @return the internal class names from the application manifests, in sorted order */
    Set<String> classesOfApplication(String view) {
        return classes.getOrDefault(view, Set.of());
    }

    /** @return the internal class names of all plugins that have such a page */
    Set<String> classesOfPlugins(String view) {
        return classesOfPlugins.getOrDefault(view, Set.of());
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
