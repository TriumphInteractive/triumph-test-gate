package com.triumphinteractive.testgate.grails;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.GraphBuilder;
import com.triumphinteractive.testgate.core.json.Digests;
import com.triumphinteractive.testgate.core.selection.ImpactGraph;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import javax.tools.ToolProvider;
import org.codehaus.groovy.control.CompilationUnit;
import org.codehaus.groovy.control.CompilerConfiguration;

/** An application that a test writes as Groovy source. The real compiler and the real graph builder read it. */
final class SyntheticApp {

    private static final String PACKAGE = "class:app/";
    private static final String VIEWS = "file:grails-app/views/";

    private final Path root;
    private final List<Path> otherClassDirs = new ArrayList<>();
    private final List<Path> librarySources = new ArrayList<>();
    private final List<Path> mainSources = new ArrayList<>();
    private final List<Path> testSources = new ArrayList<>();
    private final List<Path> javaSources = new ArrayList<>();
    private final Map<String, String> pages = new TreeMap<>();
    private final Map<String, Map<String, String>> pluginPages = new TreeMap<>();
    private boolean withoutManifest;
    private DependencyGraph graph;

    SyntheticApp(Path root) {
        this.root = root;
    }

    SyntheticApp withoutManifest() {
        withoutManifest = true;
        return this;
    }

    /** Adds a class directory of a project that the application depends on. */
    SyntheticApp other(Path classes) {
        otherClassDirs.add(classes);
        return this;
    }

    /** @param kind {@code Controller}, {@code Service}, {@code TagLib}, {@code Interceptor}, {@code UrlMappings} */
    SyntheticApp artefact(String kind, String name, String body) throws IOException {
        String directory = Map.of("Service", "services", "TagLib", "taglib").getOrDefault(kind, "controllers");
        return main("grails-app/" + directory, name, "@grails.artefact.Artefact('" + kind + "')\nclass " + name
                + " {\n" + body + "\n}\n");
    }

    SyntheticApp type(String name, String body) throws IOException {
        return main("src/main/groovy", name, "class " + name + " {\n" + body + "\n}\n");
    }

    SyntheticApp java(String name, String body) throws IOException {
        javaSources.add(write("src/main/java/app/" + name + ".java",
                "package app;\n\nclass " + name + " {\n" + body + "\n}\n"));
        return this;
    }

    private SyntheticApp main(String directory, String name, String source) throws IOException {
        mainSources.add(write(directory + "/app/" + name + ".groovy", "package app\n\n" + source));
        return this;
    }

    /** A stand-in for a class of a library, which is no part of the application. */
    SyntheticApp library(String source) throws IOException {
        librarySources.add(write("build/stub-sources/Library" + librarySources.size() + ".groovy", source));
        return this;
    }

    SyntheticApp test(String name, String body) throws IOException {
        testSources.add(write("src/test/groovy/app/" + name + ".groovy", "package app\n\nclass " + name
                + " {\n@org.junit.jupiter.api.Test\nvoid test() {\n" + body + "\n}\n}\n"));
        return this;
    }

    /** @param type a class of the application that the page uses, or {@code null} */
    SyntheticApp page(String view, String text, String type) throws IOException {
        write("grails-app/views/" + view + ".gsp", text);
        String name = "gsp_" + view.replaceAll("\\W", "_") + "_gsp";
        pages.put(view, name);
        mainSources.add(pageClass(name, text, type));
        return this;
    }

    /** @param plugin directory of a project that the application depends on */
    SyntheticApp pluginPage(String plugin, String view, String text) throws IOException {
        write(plugin + "/grails-app/views/" + view + ".gsp", text);
        String name = "gsp_" + plugin + "_" + view.replaceAll("\\W", "_") + "_gsp";
        pageClass(name, text, null);
        pluginPages.computeIfAbsent(plugin, key -> new TreeMap<>()).put(view, name);
        return this;
    }

    private Path pageClass(String name, String text, String type) throws IOException {
        String checksum = Digests.sha256(text.getBytes(StandardCharsets.UTF_8));
        return write("build/page-sources/" + name + ".groovy", "class " + name
                + " {\nstatic final String SOURCE_CHECKSUM = '" + checksum + "'\n"
                + (type == null ? "" : "app." + type + " used\n") + "}\n");
    }

    SyntheticApp page(String view, String text) throws IOException {
        return page(view, text, null);
    }

    private Path write(String path, String text) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    SyntheticApp build() throws IOException {
        Path stubs = root.resolve("build/stubs");
        Path main = root.resolve("build/classes/groovy/main");
        Path test = root.resolve("build/classes/groovy/test");
        library("package grails.artefact\n\n@interface Artefact {\nString value()\n}\n");
        compile(librarySources, stubs, List.of());
        compile(mainSources, main, List.of(stubs));
        for (Path source : javaSources) {
            int result = ToolProvider.getSystemJavaCompiler()
                    .run(null, null, null, "-d", main.toString(), source.toString());
            if (result != 0) {
                throw new IllegalArgumentException("Does not compile: " + source);
            }
        }
        compile(testSources, test, List.of(stubs, main));
        if (!withoutManifest) {
            manifest(main, pages);
        }
        List<Path> otherViews = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> plugin : pluginPages.entrySet()) {
            Path classes = root.resolve(plugin.getKey() + "/build/gsp-classes");
            compile(plugin.getValue().values().stream()
                    .map(name -> root.resolve("build/page-sources/" + name + ".groovy")).toList(), classes, List.of());
            manifest(classes, plugin.getValue());
            other(classes);
            otherViews.add(root.resolve(plugin.getKey() + "/grails-app/views"));
        }
        SortedMap<String, List<Path>> tests = new TreeMap<>(Map.of(":test", List.of(test)));
        List<Path> mainClassDirs = new ArrayList<>(List.of(main));
        mainClassDirs.addAll(otherClassDirs);
        ProjectLayout layout = new ProjectLayout(root, root, mainClassDirs, tests,
                List.of(root.resolve("grails-app/controllers"), root.resolve("grails-app/services"),
                        root.resolve("grails-app/taglib"), root.resolve("src/main/groovy"),
                        root.resolve("src/main/java")),
                List.of(root.resolve("src/test/groovy")), otherViews, List.of(), new TreeSet<>(List.of("grails")),
                otherClassDirs);
        graph = GraphBuilder.build(layout, null, List.of(new GrailsGraphContributor()));
        return this;
    }

    private void manifest(Path classes, Map<String, String> compiled) throws IOException {
        StringBuilder manifest = new StringBuilder();
        compiled.forEach((view, name) -> manifest.append("/WEB-INF/grails-app/views/").append(view).append(".gsp=")
                .append(name).append('\n'));
        write(root.relativize(classes) + "/gsp/views.properties", manifest.toString());
    }

    private static void compile(List<Path> sources, Path target, List<Path> classpath) throws IOException {
        Files.createDirectories(target);
        if (sources.isEmpty()) {
            return;
        }
        CompilerConfiguration configuration = new CompilerConfiguration();
        configuration.setTargetDirectory(target.toFile());
        configuration.setClasspathList(classpath.stream().map(Path::toString).toList());
        CompilationUnit unit = new CompilationUnit(configuration);
        sources.forEach(source -> unit.addSource(source.toFile()));
        unit.compile();
    }

    DependencyGraph graph() {
        return graph;
    }

    Set<String> unanalyzable() {
        return graph.unanalyzableFiles().keySet();
    }

    /** Pages that a page, a route, or a class with its closures has an edge to, as paths without the extension. */
    Set<String> pagesOf(String node, String kind) {
        return graph.edges().stream().filter(edge -> (edge.source() + "$").startsWith(node + "$")
                        && edge.kind().equals(kind) && edge.target().startsWith(VIEWS)).map(Edge::target)
                .map(target -> target.substring(VIEWS.length(), target.length() - 4))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    Set<String> pagesOfClass(String name) {
        return pagesOf(PACKAGE + name, "renders");
    }

    Set<String> pagesOfPage(String view) {
        return pagesOf(VIEWS + view + ".gsp", "renders");
    }

    boolean hasEdge(String source, String target, String kind) {
        return graph.edges().contains(new Edge(PACKAGE + source, PACKAGE + target, kind));
    }

    /** The test classes that the selector finds for a changed class. */
    Set<String> testsOfClass(String name) {
        return tests(PACKAGE + name);
    }

    /** The test classes that the selector finds for a changed page. */
    Set<String> testsOfPage(String view) {
        return tests(VIEWS + view + ".gsp");
    }

    private Set<String> tests(String node) {
        return new ImpactGraph(List.of(graph), null).withOwners(Set.of(node)).nodes().stream()
                .filter(reached -> reached.startsWith("test:app."))
                .map(reached -> reached.substring("test:app.".length())).collect(Collectors.toCollection(TreeSet::new));
    }
}
