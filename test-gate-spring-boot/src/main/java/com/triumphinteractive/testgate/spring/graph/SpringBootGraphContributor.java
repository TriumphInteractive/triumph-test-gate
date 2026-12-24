package com.triumphinteractive.testgate.spring.graph;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.GraphContext;
import com.triumphinteractive.testgate.core.graph.GraphContributor;
import com.triumphinteractive.testgate.core.graph.GraphSink;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.spring.graph.ClassScan.Method;

/**
 * Edges for HTTP routes and for Thymeleaf, FreeMarker, and Mustache templates.
 *
 * <p>Views of a controller hang on {@code route:controller-views/<fully qualified name>}, never on the controller.
 * Every other class, tests included, gets a direct edge to each template that one of its string constants names.
 *
 * <p>Names that are computed are matched as patterns. If nothing is known about a name, the class or template
 * depends on <em>all</em> templates.
 *
 * <p>A template is declared as unanalyzable if no code of the project leads to it by name, because
 * then something else renders it: that includes the error pages and the welcome page, which Spring Boot finds by
 * convention. The same holds for everything that such a template includes.
 */
public final class SpringBootGraphContributor implements GraphContributor {

    static final String ADAPTER = "spring-boot";

    private static final Set<String> LIFECYCLE_ANNOTATIONS = Set.of("jakarta/annotation/PostConstruct",
            "org/springframework/context/event/EventListener");
    private static final Set<String> LIFECYCLE_METHODS = Set.of("afterPropertiesSet", "afterSingletonsInstantiated",
            "onApplicationEvent", "run", "start");
    private static final String MODEL_AND_VIEW = "org/springframework/web/servlet/ModelAndView";
    private static final Set<String> VIEW_TYPES = Set.of("Ljava/lang/String;", "Ljava/lang/Object;",
            "Ljava/lang/CharSequence;");

    /** @param names view names that select this template, with and without extension */
    private record Template(String path, boolean test, Set<String> names, Set<ViewPattern> references,
                            String problem) {
    }

    @Override
    public String adapter() {
        return ADAPTER;
    }

    @Override
    public void contribute(GraphContext context, GraphSink sink) throws IOException {
        Map<String, ClassScan> classes = new TreeMap<>();
        Set<String> strings = new HashSet<>();
        for (String name : context.classes().keySet()) {
            ClassScan scan = ClassScan.of(context.classBytes(name));
            classes.put(name, scan);
            strings.addAll(scan.strings);
        }
        Routes routes = new Routes(classes);
        Set<String> controllers = new TreeSet<>();
        for (ClassScan scan : classes.values()) {
            if (routes.isController(scan)) {
                controllers.add(scan.name);
            }
        }
        boolean welcomeRoute = addRoutes(context, sink, classes, routes, controllers);

        List<Template> templates = templates(context, strings);
        if (templates.isEmpty()) {
            return;
        }
        ViewNames viewNames = new ViewNames(context, classes, routes);
        Set<Template> named = new HashSet<>();
        for (ClassScan scan : classes.values()) {
            boolean test = context.classes().get(scan.name).testClass();
            String controller = enclosingController(scan.name, controllers);
            ViewNames.Found found = viewNames.of(scan, controller != null && controller.equals(scan.name));
            String source = NodeIds.classNode(scan.name);
            if (controller != null) {
                source = NodeIds.controllerViews(controller.replace('/', '.'));
                connect(sink, NodeIds.classNode(scan.name), found.duringStartup(), templates, "view", null, test);
            }
            if (connect(sink, source, found.names(), templates, "view", named, test) && controller != null) {
                sink.edge(source, NodeIds.classNode(controller), EdgeKinds.ROUTE_OWNER);
            }
        }
        for (Template template : templates) {
            connect(sink, NodeIds.fileNode(template.path()), template.references(), templates, "template", null, false);
        }
        declare(sink, templates, named, customResolver(classes.values()), welcomeRoute);
    }

    private static boolean addRoutes(GraphContext context, GraphSink sink, Map<String, ClassScan> classes,
                                     Routes routes,
                                     Set<String> controllers) {
        boolean welcomeRoute = false;
        for (ClassScan scan : classes.values()) {
            Set<Routes.Mapping> mappings = new HashSet<>();
            if (controllers.contains(scan.name)) {
                for (ClassScan type : routes.hierarchy(scan)) {
                    type.methods.stream().map(method -> routes.mapping(scan, method)).filter(Objects::nonNull)
                            .forEach(mappings::add);
                }
            } else {
                mappings.addAll(Routes.functional(context.classBytes(scan.name), scan));
            }
            for (Routes.Mapping mapping : mappings) {
                for (String path : mapping.paths()) {
                    Collection<String> methods = mapping.methods().isEmpty() ? Set.of("*") : mapping.methods();
                    methods.forEach(method ->
                            sink.edge(NodeIds.httpRoute(method, path), NodeIds.classNode(scan.name), "route"));
                    welcomeRoute |= path.equals("/") && !context.classes().get(scan.name).testClass()
                            && (methods.contains("*") || methods.contains("GET"));
                }
            }
        }
        return welcomeRoute;
    }

    /** A nested class of a controller belongs to the controller. */
    private static String enclosingController(String name, Set<String> controllers) {
        for (String candidate = name; ; candidate = candidate.substring(0, candidate.lastIndexOf('$'))) {
            if (controllers.contains(candidate)) {
                return candidate;
            }
            if (candidate.lastIndexOf('$') <= 0) {
                return null;
            }
        }
    }

    private static List<Template> templates(GraphContext context, Set<String> strings) throws IOException {
        Map<Path, Boolean> resourceDirs = new LinkedHashMap<>();
        context.layout().mainResourceDirs().forEach(directory -> resourceDirs.put(directory, false));
        context.layout().testResourceDirs().forEach(directory -> resourceDirs.putIfAbsent(directory, true));
        List<TemplateSettings> settings = TemplateSettings.read(List.copyOf(resourceDirs.keySet()), strings);
        Map<String, Candidate> candidates = new TreeMap<>();
        for (Map.Entry<Path, Boolean> resources : resourceDirs.entrySet()) {
            for (TemplateSettings setting : settings) {
                for (String location : setting.directories()) {
                    Path root = resources.getKey().resolve(location);
                    if (!Files.isDirectory(root)) {
                        continue;
                    }
                    List<Path> files;
                    try (Stream<Path> tree = Files.walk(root)) {
                        files = tree.filter(Files::isRegularFile).sorted().toList();
                    }
                    for (Path file : files) {
                        String name = root.relativize(file).toString().replace('\\', '/');
                        String suffix = setting.suffixes().stream().filter(name::endsWith).findFirst().orElse(null);
                        if (suffix != null) {
                            String path = context.relativize(file);
                            candidates.putIfAbsent(path, new Candidate(path, name, suffix, setting,
                                    resources.getValue(), readUtf8(file)));
                        }
                    }
                }
            }
        }
        Map<String, Set<String>> parameters = TemplateReferences.templateParameters(candidates.values().stream()
                .filter(file -> file.content() != null && file.settings().engine() == TemplateSettings.Engine.THYMELEAF)
                .map(Candidate::content).toList());
        return candidates.values().stream().map(candidate -> template(candidate, parameters)).toList();
    }

    /** @param content {@code null} if the file is not valid UTF-8 */
    private record Candidate(String path, String name, String suffix, TemplateSettings settings, boolean test,
                             String content) {
    }

    private static String readUtf8(Path file) throws IOException {
        try {
            return Files.readString(file);
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static Template template(Candidate file, Map<String, Set<String>> parameters) {
        String withoutSuffix = file.name().substring(0, file.name().length() - file.suffix().length());
        Set<String> names = new TreeSet<>(List.of(file.name(), withoutSuffix));
        if (file.settings().engine() == TemplateSettings.Engine.FREEMARKER) {
            // Localized lookup: orders_en_US.ftlh is found under the name orders.ftlh.
            String neutral = withoutSuffix.replaceFirst("_[a-z]{2,3}(_[A-Z]{2})?$", "");
            names.addAll(List.of(neutral, neutral + file.suffix()));
        }
        if (file.content() == null) {
            return new Template(file.path(), file.test(), names, Set.of(ViewPattern.ANY), "not valid UTF-8");
        }
        return new Template(file.path(), file.test(), names, TemplateReferences.find(file.settings().engine(),
                file.name(), file.content(), parameters), file.settings().unresolved());
    }

    /**
     * @param named receives the templates that production code, or a test in case of a test resource, refers to by name
     * @return whether there is any edge
     */
    private static boolean connect(GraphSink sink, String source, Set<ViewPattern> patterns, List<Template> templates,
                                   String kind, Set<Template> named, boolean test) {
        boolean connected = false;
        for (Template template : templates) {
            String target = NodeIds.fileNode(template.path());
            boolean byName = false;
            boolean dynamic = false;
            for (ViewPattern pattern : patterns) {
                if (pattern.any()) {
                    dynamic = true;
                } else if (template.names().stream().anyMatch(pattern::matches)) {
                    byName = true;
                }
            }
            if ((byName || dynamic) && !source.equals(target)) {
                sink.edge(source, target, byName ? kind : kind + "-dynamic");
                connected = true;
            }
            if (byName && named != null && (template.test() || !test)) {
                named.add(template);
            }
        }
        return connected;
    }

    private static String customResolver(Collection<ClassScan> classes) {
        for (ClassScan scan : classes) {
            for (String type : scan.instantiated) {
                if (type.matches("(org/thymeleaf|org/springframework/web|freemarker|com/samskivert)/.*"
                        + "(TemplateResolver|ViewResolver|FreeMarkerConfigurer|FreeMarkerConfigurationFactoryBean"
                        + "|TemplateLoader|template/Configuration)")) {
                    return scan.name.replace('/', '.') + " creates its own "
                            + type.substring(type.lastIndexOf('/') + 1);
                }
            }
        }
        return null;
    }

    private static void declare(GraphSink sink, List<Template> templates, Set<Template> named, String customResolver,
                                boolean welcomeRoute) {
        Set<Template> reached = closure(templates, named, false);
        Set<Template> unknownUse = new HashSet<>();
        for (Template template : templates) {
            if (!reached.contains(template) || conventional(template, welcomeRoute)) {
                unknownUse.add(template);
            }
        }
        Set<Template> tainted = closure(templates, unknownUse, true);
        for (Template template : templates) {
            String reason = template.problem() != null ? template.problem() : customResolver;
            if (reason == null && conventional(template, welcomeRoute)) {
                reason = "Spring Boot renders this template by convention";
            } else if (reason == null && unknownUse.contains(template)) {
                reason = "no class of the project refers to this template by name";
            } else if (reason == null && tainted.contains(template)) {
                reason = "included by a template that no class of the project refers to by name";
            }
            if (reason == null) {
                sink.file(template.path());
            } else {
                sink.unanalyzable(template.path(), reason);
            }
        }
    }

    private static boolean conventional(Template template, boolean welcomeRoute) {
        return template.names().stream().anyMatch(name ->
                name.equals("error") || name.startsWith("error/") || name.equals("index") && !welcomeRoute);
    }

    /** The templates and everything that they include, optionally also through names that are not known at all. */
    private static Set<Template> closure(List<Template> templates, Set<Template> start, boolean dynamic) {
        Set<Template> closure = new HashSet<>(start);
        Deque<Template> queue = new ArrayDeque<>(start);
        while (!queue.isEmpty()) {
            Set<ViewPattern> references = queue.remove().references();
            for (Template candidate : templates) {
                if (!closure.contains(candidate) && references.stream().anyMatch(pattern ->
                        (dynamic || !pattern.any()) && candidate.names().stream().anyMatch(pattern::matches))) {
                    closure.add(candidate);
                    queue.add(candidate);
                }
            }
        }
        return closure;
    }

    /** Collects the view names that a class can produce. */
    private static final class ViewNames {

        /** @param duringStartup names in methods of a controller that Spring calls while the context starts */
        record Found(Set<ViewPattern> names, Set<ViewPattern> duringStartup) {
        }

        private final GraphContext context;
        private final Map<String, ClassScan> classes;
        private final Routes routes;
        private final Set<String> extended = new HashSet<>();

        ViewNames(GraphContext context, Map<String, ClassScan> classes, Routes routes) {
            this.context = context;
            this.classes = classes;
            this.routes = routes;
            classes.values().forEach(scan -> extended.addAll(scan.supertypes));
        }

        Found of(ClassScan scan, boolean controller) {
            Set<ViewPattern> names = new TreeSet<>();
            Set<ViewPattern> duringStartup = new TreeSet<>();
            scan.strings.forEach(text -> addConstant(names, text));
            for (Method method : scan.methods) {
                Set<ViewPattern> sinks = new TreeSet<>();
                if (method.calls().stream().anyMatch(call -> isSink(call.owner(), call.name(), call.descriptor()))) {
                    for (StringFlow.CallSite site : flow(scan, method).calls()) {
                        StringFlow.Call target = site.target();
                        if (isSink(target.owner(), target.name(), target.descriptor())) {
                            resolve(site.arguments().getFirst(), sinks, new HashSet<>());
                        }
                    }
                } else if (scan.groovy() && scan.typeConstants.contains(MODEL_AND_VIEW)) {
                    // Dynamic Groovy hides the constructor call.
                    sinks.add(ViewPattern.ANY);
                }
                names.addAll(sinks);
                if (controller && (method.isAnnotated(LIFECYCLE_ANNOTATIONS)
                        || LIFECYCLE_METHODS.contains(method.name()))) {
                    method.strings().forEach(text -> addConstant(duringStartup, text));
                    duringStartup.addAll(sinks);
                }
            }
            if (controller) {
                for (ClassScan type : routes.hierarchy(scan)) {
                    type.methods.forEach(method -> addHandler(scan, type, method, names));
                }
            }
            return new Found(names, duringStartup);
        }

        /** Any constant may be a view name. For a pattern to be plausible it needs a directory. */
        private static void addConstant(Set<ViewPattern> names, String text) {
            ViewPattern pattern = ViewPattern.ofViewName(text);
            if (pattern != null && (pattern.literal() || pattern.text().contains("/") && !pattern.any())) {
                names.add(pattern);
            }
        }

        private void addHandler(ClassScan controller, ClassScan declaring, Method method, Set<ViewPattern> names) {
            boolean exceptionHandler = method.isAnnotated(
                    Set.of("org/springframework/web/bind/annotation/ExceptionHandler"));
            Routes.Mapping mapping = routes.mapping(controller, method);
            if (mapping == null && !exceptionHandler || routes.writesBody(controller, method)) {
                return;
            }
            Set<StringFlow.Source> sources = new HashSet<>();
            String returnType = Type.getReturnType(method.descriptor()).getDescriptor();
            if (!VIEW_TYPES.contains(returnType)) {
                sources.add(StringFlow.Unknown.NULL);
            } else if ((method.access() & Opcodes.ACC_ABSTRACT) == 0) {
                sources.addAll(flow(declaring, method).returned());
            }
            if (sources.remove(StringFlow.Unknown.NULL) && mapping != null) {
                // Without a view name, Spring derives it from the request path.
                for (String path : mapping.paths()) {
                    String name = path.replaceAll("\\{[^}]*}|\\*+", String.valueOf(ViewPattern.WILDCARD))
                            .replaceFirst("\\.\\w+$", "");
                    ViewPattern pattern = ViewPattern.ofViewName(name);
                    if (pattern != null) {
                        names.add(pattern);
                    }
                }
            }
            resolve(sources, names, new HashSet<>());
        }

        private StringFlow.Result flow(ClassScan scan, Method method) {
            return StringFlow.analyze(context.classBytes(scan.name), method.name(), method.descriptor());
        }

        private void resolve(Set<StringFlow.Source> sources, Set<ViewPattern> names, Set<StringFlow.Call> visited) {
            for (StringFlow.Source source : sources) {
                switch (source) {
                    case StringFlow.Text text -> {
                        ViewPattern pattern = ViewPattern.ofViewName(text.value());
                        if (pattern != null) {
                            names.add(pattern);
                        }
                    }
                    case StringFlow.Call call -> {
                        if (visited.add(call)) {
                            Method callee = onlyImplementation(call);
                            if (callee == null) {
                                names.add(ViewPattern.ANY);
                            } else {
                                resolve(flow(classes.get(call.owner()), callee).returned(), names, visited);
                            }
                        }
                    }
                    case StringFlow.Unknown.VALUE -> names.add(ViewPattern.ANY);
                    case StringFlow.Unknown.NULL -> {
                        // no view name
                    }
                }
            }
        }

        /** The called project method, if no other method can run instead. */
        private Method onlyImplementation(StringFlow.Call call) {
            ClassScan owner = classes.get(call.owner());
            if (owner == null) {
                return null;
            }
            for (Method method : owner.methods) {
                if (method.name().equals(call.name()) && method.descriptor().equals(call.descriptor())) {
                    boolean fixed = !extended.contains(owner.name)
                            || (method.access() & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL)) != 0;
                    return fixed && (method.access() & Opcodes.ACC_ABSTRACT) == 0 ? method : null;
                }
            }
            return null;
        }

        /** Whether the first argument of the call is the name of a view or template. */
        private static boolean isSink(String owner, String name, String descriptor) {
            if (!descriptor.startsWith("(Ljava/lang/String;")) {
                return false;
            }
            return switch (name) {
                case "<init>" -> owner.equals(MODEL_AND_VIEW)
                        || owner.equals("org/thymeleaf/TemplateSpec");
                case "setViewName" -> owner.startsWith("org/springframework/web/");
                case "resolveViewName" -> owner.endsWith("ViewResolver");
                case "view" -> owner.endsWith("/result/view/Rendering");
                case "fragment", "with" -> owner.contains("/view/FragmentsRendering");
                case "process", "processThrottled" -> owner.startsWith("org/thymeleaf/")
                        && owner.endsWith("TemplateEngine");
                case "getTemplate" -> owner.equals("freemarker/template/Configuration");
                case "loadTemplate" -> owner.startsWith("com/samskivert/mustache/Mustache$Compiler");
                default -> false;
            };
        }
    }
}
