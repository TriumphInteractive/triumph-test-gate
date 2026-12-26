package com.triumphinteractive.testgate.spring.graph;

import java.io.File;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.objectweb.asm.ClassReader;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.GraphContext;
import com.triumphinteractive.testgate.core.graph.GraphSink;

/** A project on disk with compiled classes and templates, and the result of the contributor. */
final class SampleProject implements GraphContext, GraphSink {

    static final String IMPORTS = """
            import org.springframework.stereotype.*;
            import org.springframework.web.bind.annotation.*;
            import org.springframework.web.servlet.ModelAndView;
            import org.springframework.ui.Model;
            """;

    final TreeSet<Edge> edges = new TreeSet<>();
    final TreeSet<String> files = new TreeSet<>();
    final TreeMap<String, String> unanalyzable = new TreeMap<>();
    final TreeMap<String, String> unknownUsers = new TreeMap<>();

    private final Path root;
    private final TreeMap<String, ClassInfo> classes = new TreeMap<>();
    private final List<Path> sources = new ArrayList<>();
    private final List<Path> testSources = new ArrayList<>();

    SampleProject(Path root) {
        this.root = root;
    }

    private void write(String path, String content) {
        try {
            Files.createDirectories(root.resolve(path).getParent());
            Files.writeString(root.resolve(path), content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** @param name fully qualified class name; the package and Spring imports are added */
    SampleProject java(String name, String body) {
        return source("src/main/java/", sources, name, body);
    }

    SampleProject testJava(String name, String body) {
        return source("src/test/java/", testSources, name, body);
    }

    private SampleProject source(String directory, List<Path> list, String name, String body) {
        int dot = name.lastIndexOf('.');
        String path = directory + name.replace('.', '/') + ".java";
        write(path, "package " + name.substring(0, dot) + ";\n"
                + (name.startsWith("app.") ? IMPORTS : "") + body);
        list.add(root.resolve(path));
        return this;
    }

    SampleProject resource(String path, String content) {
        write("src/main/resources/" + path, content);
        return this;
    }

    SampleProject template(String name, String content) {
        return resource("templates/" + name, content);
    }

    SampleProject testResource(String path, String content) {
        write("src/test/resources/" + path, content);
        return this;
    }

    SampleProject analyze() throws IOException {
        compile(sources, "main", false);
        compile(testSources, "test", true);
        new SpringBootGraphContributor().contribute(this, this);
        return this;
    }

    private void compile(List<Path> files, String name, boolean test) throws IOException {
        Path output = Files.createDirectories(root.resolve("build/" + name));
        if (files.isEmpty()) {
            return;
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        StringWriter messages = new StringWriter();
        String classPath = System.getProperty("java.class.path") + File.pathSeparator + root.resolve("build/main");
        boolean success = compiler.getTask(messages, null, null,
                List.of("-proc:none", "-d", output.toString(), "-cp", classPath), null,
                compiler.getStandardFileManager(null, null, null).getJavaFileObjectsFromPaths(files)).call();
        if (!success) {
            throw new IllegalStateException(messages.toString());
        }
        try (Stream<Path> tree = Files.walk(output)) {
            for (Path file : tree.filter(path -> path.toString().endsWith(".class")).toList()) {
                ClassReader reader = new ClassReader(Files.readAllBytes(file));
                TreeSet<String> supertypes = new TreeSet<>(Arrays.asList(reader.getInterfaces()));
                supertypes.add(reader.getSuperName());
                classes.put(reader.getClassName(), new ClassInfo(reader.getClassName(), null, "", new TreeMap<>(),
                        supertypes, new TreeSet<>(), false, test, false, new TreeSet<>(), null, new TreeSet<>()));
            }
        }
    }

    TreeSet<String> targets(String source, String kind) {
        TreeSet<String> targets = new TreeSet<>();
        for (Edge edge : edges) {
            if (edge.source().equals(source) && edge.kind().equals(kind)) {
                targets.add(edge.target().replace("file:src/main/resources/templates/", ""));
            }
        }
        return targets;
    }

    static String path(String template) {
        return "src/main/resources/templates/" + template;
    }

    @Override
    public ProjectLayout layout() {
        return new ProjectLayout(root, root, List.of(root.resolve("build/main")), new TreeMap<>(),
                List.of(root.resolve("src/main/java")), List.of(root.resolve("src/test/java")),
                List.of(root.resolve("src/main/resources")), List.of(root.resolve("src/test/resources")),
                new TreeSet<>(List.of("spring-boot")));
    }

    @Override
    public SortedMap<String, ClassInfo> classes() {
        return classes;
    }

    @Override
    public byte[] classBytes(String internalName) {
        String output = classes.get(internalName).testClass() ? "test" : "main";
        try {
            return Files.readAllBytes(root.resolve("build/" + output + "/" + internalName + ".class"));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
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
