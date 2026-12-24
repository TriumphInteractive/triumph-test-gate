package com.triumphinteractive.testgate.core.coverage;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import com.triumphinteractive.testgate.core.graph.DependencyGraph;
import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.NodeIds;

/**
 * Groovy server pages that a test JVM compiled from source. The class name of such a page is made from the absolute path
 * of the file. This class translates it to the precompiled class of the same file.
 */
public final class RuntimePages {

    /** Kind of the edges between a precompiled page class and its file. */
    static final String EDGE_KIND = "gsp-class";

    private static final Pattern NOT_A_WORD_CHARACTER = Pattern.compile("[^\\w\\d]");
    /** Given by the Grails testing support to a template that a test passes as text. */
    private static final Pattern INLINE_TEMPLATE = Pattern.compile("test_[0-9]+");

    private final DependencyGraph graph;
    /** Runtime class name to the files that get it. */
    private final Map<String, SortedSet<String>> files = new HashMap<>();
    /** File to its precompiled classes, without nested ones. */
    private final Map<String, SortedSet<String>> compiled = new TreeMap<>();

    /** @param repoRoot the repository root as text, in the style of the operating system that recorded */
    RuntimePages(DependencyGraph graph, String repoRoot) {
        this.graph = graph;
        for (Edge edge : graph.edges()) {
            if (edge.kind().equals(EDGE_KIND) && edge.source().startsWith(NodeIds.CLASS)
                    && edge.target().startsWith(NodeIds.FILE)) {
                String page = edge.source().substring(NodeIds.CLASS.length());
                String file = edge.target().substring(NodeIds.FILE.length());
                addFile(repoRoot, file);
                if (page.indexOf('$') < 0) {
                    compiled.computeIfAbsent(file, key -> new TreeSet<>()).add(page);
                }
            }
        }
        // A page without a precompiled class can still have the same runtime name as another one.
        graph.declaredFiles().stream().filter(file -> file.endsWith(".gsp")).forEach(file -> addFile(repoRoot, file));
    }

    /** The class name that {@code GroovyPagesTemplateEngine} gives to a page that it compiles at run time. */
    public static String className(Path gspFile) {
        return className(gspFile.toAbsolutePath().toString());
    }

    /** @param absolutePath in the style of any operating system */
    static String className(String absolutePath) {
        String path = absolutePath.startsWith("/") ? absolutePath.substring(1) : absolutePath;
        return NOT_A_WORD_CHARACTER.matcher(path).replaceAll("_");
    }

    /** Whether a recorded class without a class file is a page. Nested classes included. */
    static boolean isPage(String className) {
        String page = topLevel(className);
        return page.indexOf('/') < 0
                && (page.endsWith("_gsp") || page.startsWith("gsp_") || INLINE_TEMPLATE.matcher(page).matches());
    }

    /** Its text belongs to the test, which needs no edge to itself. */
    static boolean isInlineTemplate(String className) {
        return INLINE_TEMPLATE.matcher(topLevel(className)).matches();
    }

    /**
     * @return internal name of the precompiled class
     * @throws IllegalArgumentException if there is not exactly one; the message says why
     */
    String translate(String className) {
        String page = topLevel(className);
        SortedSet<String> candidates = files.getOrDefault(page, new TreeSet<>());
        if (candidates.size() != 1) {
            throw new IllegalArgumentException(candidates.isEmpty()
                    ? "Page class " + page + " belongs to no known .gsp file"
                    : "Page class " + page + " can belong to each of " + candidates);
        }
        SortedSet<String> classes = compiled.getOrDefault(candidates.first(), new TreeSet<>());
        if (classes.size() != 1) {
            throw new IllegalArgumentException(
                    "The page " + candidates.first() + " does not have exactly one precompiled class: " + classes);
        }
        String nested = classes.first() + className.substring(page.length());
        return graph.classes().containsKey(nested) ? nested : classes.first();
    }

    private void addFile(String repoRoot, String file) {
        files.computeIfAbsent(className(repoRoot + "/" + file), key -> new TreeSet<>()).add(file);
    }

    private static String topLevel(String className) {
        int nested = className.indexOf('$');
        return nested < 0 ? className : className.substring(0, nested);
    }
}
