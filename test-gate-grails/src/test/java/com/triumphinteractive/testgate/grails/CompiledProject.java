package com.triumphinteractive.testgate.grails;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.GraphContext;
import com.triumphinteractive.testgate.core.graph.GraphSink;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Opcodes;

/** Class files of a project on disk, with the parts of {@link ClassInfo} that the adapter reads. */
final class CompiledProject implements GraphContext, GraphSink {

    private static final List<String> SOURCES = List.of("grails-app/controllers", "grails-app/services",
            "grails-app/domain", "grails-app/taglib", "grails-app/init", "src/main/groovy", "src/main/java",
            "src/test/groovy", "src/integration-test/groovy");

    final SortedSet<Edge> edges = new TreeSet<>();
    final SortedSet<String> files = new TreeSet<>();
    final SortedMap<String, String> unanalyzable = new TreeMap<>();
    final SortedMap<String, String> unknownUsers = new TreeMap<>();
    private final Path root;
    private final ProjectLayout layout;
    private final SortedMap<String, ClassInfo> classes = new TreeMap<>();
    private final Map<String, byte[]> bytes = new TreeMap<>();

    CompiledProject(Path root) throws IOException {
        this.root = root;
        Path build = root.resolve("build");
        List<Path> main = List.of(build.resolve("classes/java/main"), build.resolve("classes/groovy/main"),
                build.resolve("gsp-classes/main"));
        SortedMap<String, List<Path>> tests = new TreeMap<>(Map.of(
                ":test", List.of(build.resolve("classes/groovy/test")),
                ":integrationTest", List.of(build.resolve("classes/groovy/integrationTest"))));
        layout = new ProjectLayout(root, root, main, tests, List.of(), List.of(), List.of(), List.of(),
                new TreeSet<>(List.of("grails")));
        for (Path directory : main) {
            scan(directory, false);
        }
        for (List<Path> directories : tests.values()) {
            for (Path directory : directories) {
                scan(directory, true);
            }
        }
    }

    private void scan(Path directory, boolean test) throws IOException {
        if (!Files.isDirectory(directory)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(directory)) {
            for (Path file : walk.filter(path -> path.toString().endsWith(".class")).toList()) {
                byte[] content = Files.readAllBytes(file);
                ClassReader reader = new ClassReader(content);
                SortedSet<String> supertypes = new TreeSet<>(List.of(reader.getInterfaces()));
                if (reader.getSuperName() != null) {
                    supertypes.add(reader.getSuperName());
                }
                bytes.put(reader.getClassName(), content);
                classes.put(reader.getClassName(), new ClassInfo(reader.getClassName(), sourceFile(reader), "",
                        new TreeMap<>(), supertypes, new TreeSet<>(), false, test, false, new TreeSet<>(), null, new TreeSet<>()));
            }
        }
    }

    private String sourceFile(ClassReader reader) {
        String[] name = new String[1];
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public void visitSource(String source, String debug) {
                name[0] = source;
            }
        }, ClassReader.SKIP_CODE);
        String className = reader.getClassName();
        String path = className.substring(0, className.lastIndexOf('/') + 1) + name[0];
        return SOURCES.stream().map(directory -> directory + "/" + path)
                .filter(candidate -> Files.isRegularFile(root.resolve(candidate))).findFirst().orElse(null);
    }

    CompiledProject contribute() throws IOException {
        new GrailsGraphContributor().contribute(this, this);
        return this;
    }

    boolean hasEdge(String source, String target) {
        return edges.stream().anyMatch(edge -> edge.source().equals(source) && edge.target().equals(target));
    }

    /** Everything that depends on the node. Edges of kind {@code route-owner} are not followed. */
    SortedSet<String> dependents(String node) {
        SortedSet<String> found = new TreeSet<>(List.of(node));
        boolean changed = true;
        while (changed) {
            changed = false;
            for (Edge edge : edges) {
                if (!edge.kind().equals("route-owner") && found.contains(edge.target())) {
                    changed |= found.add(edge.source());
                }
            }
        }
        return found;
    }

    @Override
    public ProjectLayout layout() {
        return layout;
    }

    @Override
    public SortedMap<String, ClassInfo> classes() {
        return classes;
    }

    @Override
    public byte[] classBytes(String internalName) {
        return bytes.get(internalName);
    }

    @Override
    public String relativize(Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    @Override
    public void edge(String source, String target, String kind) {
        edges.add(new Edge(source, target, kind));
    }

    @Override
    public void file(String repoRelativePath) {
        files.add(repoRelativePath);
    }

    @Override
    public void unanalyzable(String repoRelativePath, String reason) {
        unanalyzable.put(repoRelativePath, reason);
    }

    @Override
    public void unknownUsers(String repoRelativePath, String reason) {
        unknownUsers.put(repoRelativePath, reason);
    }
}
