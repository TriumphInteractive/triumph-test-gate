package com.triumphinteractive.testgate.core.graph;

/** Edge kinds with a meaning in the engine. Contributors may use further kinds. */
public final class EdgeKinds {

    /** Class uses class. */
    public static final String TYPE = "type";
    /** A JUnit suite explicitly selects a member class by annotation. */
    public static final String SUITE_MEMBER = "suiteMember";
    /** Class to its direct superclass or interface. */
    public static final String SUPERTYPE = "supertype";
    /** Class to its nest host, its outer class, or a member class that it does not use otherwise. */
    public static final String NEST = "nest";
    /** Class to the annotated {@code package-info} of its package. */
    public static final String PACKAGE = "package";
    /** Class to its source file: pages, and further definitions of a {@code package-info} or {@code module-info}. */
    public static final String SOURCE = "source";
    /** A string constant or annotation value names the class. */
    public static final String NAME = "name";
    /** Class that can read the text of a file: a string constant names a documentation file, or a page with its suffix. */
    public static final String READS = "reads";
    /** Class to {@link NodeIds#PROJECT_CLASSES}: it uses a library that reads class files or lists the classes of a package. */
    public static final String SCANS = "scans";
    /** Class to {@link NodeIds#PROCESSES}: it can start another process, which the recorder does not see. */
    public static final String STARTS = "starts";
    /**
     * Class to {@link NodeIds#TYPES}: it looks at the members of types, which runs nothing of them. Also to
     * {@link NodeIds#NESTED_TYPES}: it lists the nested classes of types.
     */
    public static final String INSPECTS = "inspects";
    /** Class to {@code dispatch:} node of a type that it uses. */
    public static final String DISPATCH = "dispatch";
    /** {@code dispatch:} node to a direct subtype, and to the {@code dispatch:} node of that subtype. */
    public static final String SUBTYPE = "subtype";
    /** {@code dispatch:} node to a class that implements the type with a lambda or a coerced Groovy closure. */
    public static final String LAMBDA = "lambda";
    /** {@code test:} node to its classes. */
    public static final String TEST = "test";
    /**
     * {@code route:controller-views/*} to the controller. The walk for the boot check follows it only if the controller did
     * more at boot than being created.
     */
    public static final String ROUTE_OWNER = "route-owner";

    /** Compiled page class to its GSP file, and back. */
    public static final String GSP_CLASS = "gsp-class";

    /**
     * Class to a page whose name it may put together from parts. It counts for an added or deleted page only: the
     * recording shows which tests ran a page that existed all along.
     */
    public static final String MAY_RENDER = "may-render";

    private EdgeKinds() {
    }

    /**
     * An edge from a class that takes effect only when this method of the class runs, for example because the method looks
     * up a template by a computed name. The check of what ran at boot ignores it if the method did not.
     *
     * @param method name and descriptor
     */
    public static String inMethod(String kind, String method) {
        return kind + "@" + method;
    }

    /** The method given to {@link #inMethod}, or {@code null}. */
    public static String method(String kind) {
        int separator = kind.indexOf('@');
        return separator < 0 ? null : kind.substring(separator + 1);
    }
}
