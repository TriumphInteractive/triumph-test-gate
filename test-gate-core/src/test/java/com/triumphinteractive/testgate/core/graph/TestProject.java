package com.triumphinteractive.testgate.core.graph;

import com.triumphinteractive.testgate.core.ProjectLayout;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.codehaus.groovy.control.CompilationUnit;
import org.codehaus.groovy.control.CompilerConfiguration;

/** A project in a temporary directory whose sources are compiled for real. */
final class TestProject {

    final Path root;
    final TreeSet<String> adapters = new TreeSet<>();
    /** Compiles Groovy as Grails 8 does, without invokedynamic. */
    boolean classicCallSites;
    /** Compiles Groovy with the real compiler plugin of Spock. */
    boolean spock;
    private final Path libraries;

    TestProject(Path root) {
        this.root = root;
        this.libraries = root.resolve("build/libraries");
    }

    TestProject write(String path, String content) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return this;
    }

    /** Compiles a source that is on the class path but not part of the project. */
    TestProject library(String name, String source) throws IOException {
        write("build/library-sources/" + name, source);
        java(root.resolve("build/library-sources"), libraries, "-proc:none");
        return this;
    }

    TestProject compile(String... javacOptions) throws IOException {
        for (String set : List.of("main", "test", "integrationTest")) {
            java(root.resolve("src/" + set + "/java"), classes("java", set), javacOptions);
            groovy(root.resolve("src/" + set + "/groovy"), classes("groovy", set));
        }
        return this;
    }

    Path classes(String language, String set) {
        return root.resolve("build/classes/" + language + "/" + set);
    }

    ProjectLayout layout() {
        TreeMap<String, List<Path>> tests = new TreeMap<>();
        tests.put(":test", List.of(classes("java", "test"), classes("groovy", "test")));
        List<Path> testSources = new ArrayList<>(List.of(root.resolve("src/test/java"), root.resolve("src/test/groovy")));
        if (Files.exists(root.resolve("src/integrationTest"))) {
            tests.put(":integrationTest", List.of(classes("java", "integrationTest")));
            testSources.add(root.resolve("src/integrationTest/java"));
        }
        return new ProjectLayout(root, root,
                List.of(classes("java", "main"), classes("groovy", "main")),
                tests,
                List.of(root.resolve("src/main/java"), root.resolve("src/main/groovy")),
                testSources, List.of(root.resolve("src/main/resources")), List.of(), adapters);
    }

    DependencyGraph graph(GraphContributor... contributors) throws IOException {
        return GraphBuilder.build(layout(), null, List.of(contributors));
    }

    /** Nodes that depend on the class, including itself. */
    static Set<String> affectedBy(DependencyGraph graph, String internalName) {
        return new ReverseClosure(List.of(graph.edges()), Set.of())
                .from(Set.of(NodeIds.classNode(internalName))).nodes();
    }

    private String classPath() {
        return Stream.of(classes("java", "main"), classes("groovy", "main"), classes("java", "test"), libraries)
                .map(Path::toString).reduce(System.getProperty("java.class.path"),
                        (left, right) -> left + System.getProperty("path.separator") + right);
    }

    private void java(Path sources, Path output, String... options) throws IOException {
        List<Path> files = sources(sources, ".java");
        if (files.isEmpty()) {
            return;
        }
        Files.createDirectories(output);
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        List<String> arguments = new ArrayList<>(List.of("-g", "-d", output.toString(), "-cp", classPath()));
        arguments.addAll(List.of(options));
        StringWriter messages = new StringWriter();
        try (StandardJavaFileManager manager = compiler.getStandardFileManager(null, null, null)) {
            if (!compiler.getTask(messages, manager, null, arguments, null, manager.getJavaFileObjectsFromPaths(files))
                    .call()) {
                throw new IllegalStateException(messages.toString());
            }
        }
    }

    private void groovy(Path sources, Path output) throws IOException {
        List<Path> files = sources(sources, ".groovy");
        if (files.isEmpty()) {
            return;
        }
        CompilerConfiguration configuration = new CompilerConfiguration();
        configuration.setTargetDirectory(output.toFile());
        configuration.setClasspath(classPath()
                + (spock ? System.getProperty("path.separator") + System.getProperty("testgate.spock") : ""));
        configuration.getOptimizationOptions().put(CompilerConfiguration.INVOKEDYNAMIC, !classicCallSites);
        CompilationUnit unit = new CompilationUnit(configuration);
        files.forEach(file -> unit.addSource(file.toFile()));
        unit.compile();
    }

    private static List<Path> sources(Path dir, String extension) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> files = Files.walk(dir)) {
            return files.filter(file -> file.toString().endsWith(extension)).sorted().toList();
        }
    }
}
