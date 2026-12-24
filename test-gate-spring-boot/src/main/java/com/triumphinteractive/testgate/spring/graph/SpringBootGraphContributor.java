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
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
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
 * <p>A class or template that computes the name of a template depends on <em>all</em> templates, because the variable part
 * can contain {@code ..}. The part that is known tells which templates are meant.
 *
 * <p>A template has unknown users if no code of the project leads to it by name, because
 * then something else renders it: that includes the error pages and the welcome page, which Spring Boot finds by
 * convention. The same holds for everything that such a template includes. Its own includes are known, though, unlike
 * those of a template that is declared as unanalyzable.
 */
public final class SpringBootGraphContributor implements GraphContributor {

    static final String ADAPTER = "spring-boot";

    private static final Set<String> LIFECYCLE_ANNOTATIONS = Set.of("jakarta/annotation/PostConstruct",
            "org/springframework/context/event/EventListener");
    private static final Set<String> LIFECYCLE_METHODS = Set.of("afterPropertiesSet", "afterSingletonsInstantiated",
            "onApplicationEvent", "run", "start");
    private static final Pattern ASYNCHRONOUS = Pattern.compile("\\)L(java/util/concurrent/|reactor/|io/reactivex"
            + "|org/springframework/web/context/request/async/)[^<]*<.*(String|Object|ModelAndView|Rendering|[*])");
    private static final String MODEL_AND_VIEW = "org/springframework/web/servlet/ModelAndView";
    private static final Set<String> LANGUAGES = Set.of(Locale.getISOLanguages());
    private static final Set<String> VIEW_TYPES = Set.of("Ljava/lang/String;", "Ljava/lang/Object;",
            "Ljava/lang/CharSequence;");

    /**
     * @param names          view names that select this template, with and without extension
     * @param localizedNames further names that select it for some locale, see {@link Candidate#localizedNames}
     */
    private record Template(String path, boolean test, Set<String> names, Map<String, Boolean> localizedNames,
                            Set<ViewPattern> references, String problem) {

        boolean matches(ViewPattern pattern) {
            return names.stream().anyMatch(pattern::matches)
                    || localizedNames.keySet().stream().anyMatch(pattern::matches);
        }

        /**
         * Whether the name explains why the template exists. That {@code order_form} could be the variant of
         * {@code order} for a language named "form" does not.
         */
        boolean isNamedBy(ViewPattern pattern) {
            return names.stream().anyMatch(pattern::matches) || localizedNames.entrySet().stream()
                    .anyMatch(name -> name.getValue() && pattern.matches(name.getKey()));
        }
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

        List<Candidate> candidates = candidates(context, strings);
        if (candidates.isEmpty()) {
            return;
        }
        ViewNames viewNames = new ViewNames(context, classes, routes);
        Map<String, ViewNames.Found> views = new TreeMap<>();
        for (ClassScan scan : classes.values()) {
            views.put(scan.name, viewNames.of(scan, controllers.contains(scan.name)));
        }
        List<Template> templates = templates(candidates, views.values());
        Set<Template> named = new HashSet<>();
        for (ClassScan scan : classes.values()) {
            boolean test = context.classes().get(scan.name).testClass();
            String controller = enclosingController(scan.name, controllers);
            ViewNames.Found found = views.get(scan.name);
            String source = NodeIds.classNode(scan.name);
            if (controller != null) {
                source = NodeIds.controllerViews(controller.replace('/', '.'));
                connect(sink, NodeIds.classNode(scan.name), found.duringStartup(), templates, "view", null, test,
                        found.computedIn());
            }
            if (connect(sink, source, found.names(), templates, "view", named, test,
                    controller == null ? found.computedIn() : Set.of()) && controller != null) {
                sink.edge(source, NodeIds.classNode(controller), EdgeKinds.ROUTE_OWNER);
            }
        }
        for (Template template : templates) {
            connect(sink, NodeIds.fileNode(template.path()), template.references(), templates, "template", null, false,
                    Set.of());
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

    private static List<Candidate> candidates(GraphContext context, Set<String> strings) throws IOException {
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
                                    resources.getValue(), content(setting.engine(), file)));
                        }
                    }
                }
            }
        }
        return List.copyOf(candidates.values());
    }

    private static List<Template> templates(List<Candidate> candidates, Collection<ViewNames.Found> views) {
        Set<ViewPattern> byName = new HashSet<>();
        views.forEach(found -> found.names().stream().filter(pattern -> !pattern.any()).forEach(byName::add));
        Map<String, TemplateReferences.Includes> includes = TemplateReferences.find(candidates.stream()
                .map(file -> new TemplateReferences.Source(file.path(), file.settings().engine(), file.name(),
                        file.names(), file.content())).toList(),
                names -> byName.stream().anyMatch(pattern -> names.stream().anyMatch(pattern::matches)));
        return candidates.stream().map(file -> new Template(file.path(), file.test(), file.names(),
                file.localizedNames(), includes.get(file.path()).patterns(), includes.get(file.path()).problem() != null
                        ? includes.get(file.path()).problem() : file.settings().unresolved())).toList();
    }

    /** @param content {@code null} if the file is not valid UTF-8 */
    private record Candidate(String path, String name, String suffix, TemplateSettings settings, boolean test,
                             String content) {

        private Set<String> withAndWithoutSuffix(String name) {
            return new TreeSet<>(List.of(name, name.endsWith(suffix)
                    ? name.substring(0, name.length() - suffix.length()) : name));
        }

        Set<String> names() {
            return withAndWithoutSuffix(name);
        }

        /**
         * FreeMarker looks for {@code orders_es_419.ftlh}, {@code orders_es.ftlh}, and {@code orders.ftlh} under the name
         * {@code orders.ftlh}. The suffix may be the text of any locale: numeric regions, scripts, and variants
         * included. Maps each such name to whether the suffix starts with a real language code.
         */
        Map<String, Boolean> localizedNames() {
            Map<String, Boolean> neutral = new TreeMap<>();
            if (settings.engine() == TemplateSettings.Engine.FREEMARKER) {
                int extension = name.lastIndexOf('.');
                for (int i = name.lastIndexOf('/') + 2; i < extension; i++) {
                    if (name.charAt(i) == '_') {
                        String language = name.substring(i + 1, extension).split("_", 2)[0];
                        for (String text : withAndWithoutSuffix(name.substring(0, i) + name.substring(extension))) {
                            neutral.put(text, LANGUAGES.contains(language));
                        }
                    }
                }
            }
            return neutral;
        }
    }

    /** Text of a template, {@code null} if it is not valid UTF-8. The decoupled logic of Thymeleaf belongs to it. */
    private static String content(TemplateSettings.Engine engine, Path file) throws IOException {
        String fileName = file.getFileName().toString();
        Path logic = file.resolveSibling(fileName.substring(0, fileName.lastIndexOf('.')) + ".th.xml");
        try {
            String content = Files.readString(file);
            return engine == TemplateSettings.Engine.THYMELEAF && Files.isRegularFile(logic)
                    ? content + "\n" + Files.readString(logic) : content;
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /**
     * @param named receives the templates that production code, or a test in case of a test resource, refers to by name
     * @param methods those of the source class that look up a computed name, if it is known that no other code does.
     *                Classes that only create or call the class at boot then stay independent of the templates
     * @return whether there is any edge
     */
    private static boolean connect(GraphSink sink, String source, Set<ViewPattern> patterns, List<Template> templates,
                                   String kind, Set<Template> named, boolean test, Set<String> methods) {
        boolean connected = false;
        for (Template template : templates) {
            String target = NodeIds.fileNode(template.path());
            boolean byName = false;
            boolean dynamic = false;
            boolean explained = false;
            for (ViewPattern pattern : patterns) {
                if (pattern.any()) {
                    dynamic = true;
                } else if (template.matches(pattern)) {
                    byName = true;
                    explained |= template.isNamedBy(pattern);
                }
            }
            if ((byName || dynamic) && !source.equals(target)) {
                if (byName || methods.isEmpty()) {
                    sink.edge(source, target, byName ? kind : kind + "-dynamic");
                } else {
                    methods.forEach(method -> sink.edge(source, target, EdgeKinds.inMethod(kind + "-dynamic", method)));
                }
                connected = true;
            }
            if (explained && named != null && (template.test() || !test)) {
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
            String problem = template.problem() != null ? template.problem() : customResolver;
            if (problem != null) {
                sink.unanalyzable(template.path(), problem);
            } else if (conventional(template, welcomeRoute)) {
                sink.unknownUsers(template.path(), "Spring Boot renders this template by convention");
            } else if (unknownUse.contains(template)) {
                sink.unknownUsers(template.path(), "no class of the project refers to this template by name");
            } else if (tainted.contains(template)) {
                sink.unknownUsers(template.path(),
                        "included by a template that no class of the project refers to by name");
            } else {
                sink.file(template.path());
            }
        }
    }

    private static boolean conventional(Template template, boolean welcomeRoute) {
        return Stream.concat(template.names().stream(), template.localizedNames().keySet().stream()).anyMatch(name ->
                name.equals("error") || name.startsWith("error/") || name.equals("index") && !welcomeRoute);
    }

    /**
     * The templates and everything that they include.
     *
     * @param dynamic follow every possible include, not just the ones that name a template
     */
    private static Set<Template> closure(List<Template> templates, Set<Template> start, boolean dynamic) {
        Set<Template> closure = new HashSet<>(start);
        Deque<Template> queue = new ArrayDeque<>(start);
        while (!queue.isEmpty()) {
            Set<ViewPattern> references = queue.remove().references();
            for (Template candidate : templates) {
                if (!closure.contains(candidate) && references.stream().anyMatch(pattern ->
                        (dynamic || !pattern.any()) && (dynamic ? candidate.matches(pattern) : candidate.isNamedBy(pattern)))) {
                    closure.add(candidate);
                    queue.add(candidate);
                }
            }
        }
        return closure;
    }

    /** Collects the view names that a class can produce. */
    private static final class ViewNames {

        /**
         * @param duringStartup names in methods of a controller that Spring calls while the context starts
         * @param computedIn    methods that look up a computed name, as name and descriptor
         */
        record Found(Set<ViewPattern> names, Set<ViewPattern> duringStartup, Set<String> computedIn) {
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

        /** Calls that dynamic Groovy makes and names of methods that receive a view name. */
        private static boolean isDynamicSink(ClassScan scan, String called) {
            return called.equals("init") ? scan.typeConstants.contains(MODEL_AND_VIEW)
                    : Set.of("setViewName", "resolveViewName", "process", "processThrottled", "getTemplate",
                            "loadTemplate", "setTemplateName", "render").contains(called);
        }

        Found of(ClassScan scan, boolean controller) {
            Set<ViewPattern> names = new TreeSet<>();
            Set<ViewPattern> duringStartup = new TreeSet<>();
            Set<String> computedIn = new TreeSet<>();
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
                }
                if (method.dynamicCalls().stream().anyMatch(called -> isDynamicSink(scan, called))
                        || method.references().stream().anyMatch(call ->
                                isSink(call.owner(), call.name(), call.descriptor()))) {
                    // The argument of a dynamic call or of a method reference is not visible.
                    sinks.add(ViewPattern.ANY);
                }
                names.addAll(sinks);
                if (sinks.contains(ViewPattern.ANY)) {
                    computedIn.add(method.name() + method.descriptor());
                }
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
            return new Found(names, duringStartup, computedIn);
        }

        /**
         * Any constant may be a view name. For a pattern to be plausible it needs a directory. That is only a guess, so
         * the pattern does not stand for every template, unlike a computed name that reaches a sink or is returned.
         */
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
            // An annotation of an unknown library may be a composed mapping.
            boolean handler = mapping != null || exceptionHandler || method.annotations().stream()
                    .anyMatch(annotation -> !classes.containsKey(annotation.type())
                            && !annotation.type().matches("(org/springframework|jakarta|java|groovy)/.*"));
            if (!handler || routes.writesBody(controller, method)) {
                return;
            }
            String returnType = Type.getReturnType(method.descriptor()).getDescriptor();
            boolean concrete = (method.access() & Opcodes.ACC_ABSTRACT) == 0;
            boolean defaultName = !VIEW_TYPES.contains(returnType);
            if (!defaultName && concrete) {
                defaultName = resolve(flow(declaring, method).returned(), names, new HashSet<>());
            } else if (returnType.endsWith("/ModelAndView;") && concrete) {
                // Spring's own methods return what the class built, and project classes have names of their own.
                if (flow(declaring, method).returned().stream().anyMatch(source ->
                        source instanceof StringFlow.Call call && !call.owner().startsWith("org/springframework/web/")
                                && !classes.containsKey(call.owner()))) {
                    names.add(ViewPattern.ANY);
                }
            } else if (method.signature() != null && ASYNCHRONOUS.matcher(method.signature()).find()) {
                // The name is computed later, in code that this analysis does not connect to the handler.
                names.add(ViewPattern.ANY);
            }
            if (defaultName && mapping != null) {
                // Without a view name, Spring derives it from the request path. Servers resolve ".." in it beforehand.
                for (String path : mapping.paths()) {
                    String name = path.replaceAll("\\{[^}]*}|\\*+", String.valueOf(ViewPattern.WILDCARD))
                            .replaceFirst("\\.\\w+$", "");
                    ViewPattern pattern = ViewPattern.ofViewName(name);
                    if (pattern != null) {
                        names.add(pattern);
                    }
                }
            }
        }

        private StringFlow.Result flow(ClassScan scan, Method method) {
            return StringFlow.analyze(context.classBytes(scan.name), method.name(), method.descriptor());
        }

        /** @return whether there may be no name at all */
        private boolean resolve(Set<StringFlow.Source> sources, Set<ViewPattern> names,
                                Set<StringFlow.Call> visited) {
            boolean none = false;
            for (StringFlow.Source source : sources) {
                switch (source) {
                    case StringFlow.Text text -> {
                        ViewPattern pattern = ViewPattern.ofViewName(text.value());
                        if (pattern != null) {
                            pattern.addTo(names);
                        }
                        none |= text.value().isEmpty();
                    }
                    case StringFlow.Call call -> {
                        if (visited.add(call)) {
                            Method callee = onlyImplementation(call);
                            if (callee == null) {
                                names.add(ViewPattern.ANY);
                            } else {
                                none |= resolve(flow(classes.get(call.owner()), callee).returned(), names, visited);
                            }
                        }
                    }
                    case StringFlow.Unknown.VALUE -> names.add(ViewPattern.ANY);
                    case StringFlow.Unknown.NULL -> none = true;
                }
            }
            return none;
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
                        || owner.equals("org/thymeleaf/TemplateSpec")
                        || owner.startsWith("org/thymeleaf/spring") && owner.endsWith("View");
                case "setTemplateName" -> owner.startsWith("org/thymeleaf/spring");
                case "render" -> owner.startsWith("org/springframework/web/") && owner.contains("/function/");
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
