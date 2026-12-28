package com.triumphinteractive.testgate.core.graph;

/** Builders for the canonical node identifiers. */
public final class NodeIds {

    public static final String CLASS = "class:";
    public static final String FILE = "file:";
    public static final String TEST = "test:";
    public static final String ROUTE = "route:";
    public static final String DISPATCH = "dispatch:";

    /** Has a {@code name} edge to every class that Grails finds by convention. */
    public static final String GRAILS_ARTEFACTS = ROUTE + "grails-artefacts";

    /**
     * Stands for the class files of the project. Counts as changed whenever a class differs, was added, or was deleted,
     * and whenever a source file of a class changed, even if its classes are the same for the gate.
     */
    public static final String PROJECT_CLASSES = ROUTE + "project-classes";

    /** Stands for other processes that code of the project can start. Never counts as changed. */
    public static final String PROCESSES = ROUTE + "processes";

    /** Stands for the members of types that code looks at by reflection. Never counts as changed. */
    public static final String TYPES = ROUTE + "types";

    /** Stands for the nested classes of types, which code lists by reflection. Never counts as changed. */
    public static final String NESTED_TYPES = ROUTE + "nested-types";

    private NodeIds() {
    }

    /** @param internalName for example {@code com/example/OrderService} */
    public static String classNode(String internalName) {
        return CLASS + internalName.replace('.', '/');
    }

    /** @param repoRelativePath path relative to the repository root */
    public static String fileNode(String repoRelativePath) {
        return FILE + repoRelativePath.replace('\\', '/');
    }

    /** @param className fully qualified name of the top-level test class */
    public static String testNode(String className) {
        return TEST + className;
    }

    /** Views that a controller renders, for example {@code route:controller-views/orders}. */
    public static String controllerViews(String controller) {
        return ROUTE + "controller-views/" + controller;
    }

    /** @param method upper-case HTTP method, or {@code *} */
    public static String httpRoute(String method, String path) {
        return ROUTE + "http:" + method + ":" + path;
    }

    /** For a message: the name of a class with dots, the path of a file, else the node as it is. */
    public static String describe(String node) {
        if (node.startsWith(CLASS)) {
            return node.substring(CLASS.length()).replace('/', '.');
        }
        return node.startsWith(FILE) ? node.substring(FILE.length()) : node;
    }

    /** Virtual calls through a supertype: users of the type depend on it, and it depends on each project subtype. */
    public static String dispatch(String internalName) {
        return DISPATCH + internalName;
    }
}
