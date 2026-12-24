package com.triumphinteractive.testgate.grails;

import com.triumphinteractive.testgate.core.graph.ClassInfo;
import com.triumphinteractive.testgate.core.graph.EdgeKinds;
import com.triumphinteractive.testgate.core.graph.GraphContext;
import com.triumphinteractive.testgate.core.graph.GraphContributor;
import com.triumphinteractive.testgate.core.graph.GraphSink;
import com.triumphinteractive.testgate.core.graph.NodeIds;
import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;

/** Links GSP files, layouts, tag libraries, URL mappings, and beans that are injected by name. */
public final class GrailsGraphContributor implements GraphContributor {

    static final String ADAPTER = "grails";

    /**
     * Grails discovers artefacts through the application class. The edges of kind {@code name} that start here make the
     * selector treat an added or deleted artefact like a class that is named in a string.
     */

    @Override
    public String adapter() {
        return ADAPTER;
    }

    @Override
    public void contribute(GraphContext context, GraphSink sink) throws IOException {
        new Run(context, sink).execute();
    }

    private record Controller(String className, String name, Set<String> directories, ClassStrings strings) {
    }

    private record TagLib(String className, String namespace, boolean unknownNamespace, Set<String> tags) {
    }

    private record Rendering(String page, String context) {
    }

    private static final class Run {

        private final GraphContext context;
        private final GraphSink sink;
        private final Path viewsDirectory;
        private final SortedMap<String, ClassStrings> classes = new TreeMap<>();
        private final Map<String, String> viewFiles = new TreeMap<>();
        private final Map<String, GspPage> pages = new TreeMap<>();
        private final Map<String, Controller> controllers = new TreeMap<>();
        private final List<TagLib> tagLibs = new ArrayList<>();
        private final Deque<Rendering> pending = new ArrayDeque<>();
        private final Set<Rendering> seen = new HashSet<>();
        private CompiledViews compiled;
        private Views views;

        Run(GraphContext context, GraphSink sink) {
            this.context = context;
            this.sink = sink;
            this.viewsDirectory = context.layout().projectDir().resolve("grails-app/views");
        }

        void execute() throws IOException {
            compiled = CompiledViews.load(context);
            for (String name : context.classes().keySet()) {
                if (!compiled.isPage(name)) {
                    classes.put(name, ClassStrings.of(context.classBytes(name)));
                }
            }
            readPages();
            findArtefacts();
            linkControllers();
            linkClasses();
            linkTagsInClasses();
            linkMappings();
            linkPages();
            linkBeans();
        }

        private void readPages() throws IOException {
            if (Files.isDirectory(viewsDirectory)) {
                List<Path> files;
                try (Stream<Path> walk = Files.walk(viewsDirectory)) {
                    files = walk.filter(Files::isRegularFile).sorted().toList();
                }
                for (Path file : files) {
                    String path = viewsDirectory.relativize(file).toString().replace('\\', '/');
                    if (path.endsWith(".gsp")) {
                        readPage(file, path.substring(0, path.length() - 4));
                    } else {
                        sink.unanalyzable(context.relativize(file), "Only GSP views are supported");
                    }
                }
            }
            views = new Views(viewFiles.keySet());
        }

        private void readPage(Path file, String view) throws IOException {
            String path = context.relativize(file);
            String node = NodeIds.fileNode(path);
            viewFiles.put(view, node);
            sink.file(path);
            byte[] source = Files.readAllBytes(file);
            String problem = linkCompiledPage(view, node, Digests.sha256(source));
            if (problem != null) {
                sink.unanalyzable(path, problem);
            }
            try {
                pages.put(view, GspPage.parse(new String(source, StandardCharsets.UTF_8)));
            } catch (RuntimeException | StackOverflowError e) {
                sink.unanalyzable(path, "Cannot be parsed: " + e);
                pages.put(view, GspPage.unknown());
            }
        }

        /** @return why the compiled page cannot be used, or {@code null} */
        private String linkCompiledPage(String view, String node, String checksum) {
            if (!compiled.manifestFound()) {
                return "No gsp/views.properties in the production class directories";
            }
            String page = compiled.classOf(view);
            if (page == null || !context.classes().containsKey(page)) {
                return "The page has no precompiled class";
            }
            // The class carries the types that the page uses, the file its text and tags: each depends on the other.
            sink.edge(NodeIds.classNode(page), node, EdgeKinds.GSP_CLASS);
            sink.edge(node, NodeIds.classNode(page), EdgeKinds.GSP_CLASS);
            for (String nested : context.classes().tailMap(page + "$").keySet()) {
                if (!nested.startsWith(page + "$")) {
                    break;
                }
                sink.edge(NodeIds.classNode(nested), node, EdgeKinds.GSP_CLASS);
                sink.edge(node, NodeIds.classNode(nested), EdgeKinds.GSP_CLASS);
            }
            return checksum.equals(CompiledViews.sourceChecksum(context.classBytes(page)))
                    ? null : "The precompiled class does not belong to the current source";
        }

        private void findArtefacts() {
            for (Map.Entry<String, ClassStrings> entry : classes.entrySet()) {
                String name = entry.getKey();
                String artefact = entry.getValue().artefact();
                if (artefact == null || context.classes().get(name).testClass()) {
                    continue;
                }
                sink.edge(NodeIds.GRAILS_ARTEFACTS, NodeIds.classNode(name), "name");
                if (artefact.equals("Controller")) {
                    ClassStrings strings = withInherited(name);
                    String controller = GrailsNames.logicalName(name, "Controller");
                    Set<String> directories = new LinkedHashSet<>(List.of(controller));
                    if (strings.staticString("namespace") != null) {
                        directories.add(strings.staticString("namespace") + "/" + controller);
                    }
                    controllers.put(name, new Controller(name, controller, directories, strings));
                } else if (artefact.equals("TagLib")) {
                    ClassStrings strings = withInherited(name);
                    String namespace = strings.staticString("namespace");
                    boolean declared = strings.staticFields.contains("namespace");
                    tagLibs.add(new TagLib(name, namespace == null ? "g" : namespace,
                            declared && namespace == null, strings.tags));
                }
            }
        }

        /** The class with its closures, project base classes, and project traits. */
        private ClassStrings withInherited(String name) {
            Set<String> names = new LinkedHashSet<>();
            Deque<String> open = new ArrayDeque<>(List.of(name));
            while (!open.isEmpty()) {
                String next = open.remove();
                ClassInfo info = context.classes().get(next);
                if (info == null || !names.add(next)) {
                    continue;
                }
                open.addAll(info.supertypes());
                for (String nested : classes.tailMap(next + "$").keySet()) {
                    if (!nested.startsWith(next + "$")) {
                        break;
                    }
                    names.add(nested);
                }
            }
            return ClassStrings.merge(names.stream().map(classes::get).filter(strings -> strings != null).toList());
        }

        private void linkControllers() {
            for (Controller controller : controllers.values()) {
                String route = NodeIds.controllerViews(controller.name());
                sink.edge(route, NodeIds.classNode(controller.className()), "route-owner");
                Set<String> found = new TreeSet<>();
                for (String directory : controller.directories()) {
                    found.addAll(views.below(directory));
                }
                for (String string : controller.strings().strings) {
                    found.addAll(named(string, controller.name()));
                    found.addAll(views.layouts(Name.literal(string)));
                    linkInlinePage(route, string, controller.name());
                }
                for (String view : found) {
                    sink.edge(route, viewFiles.get(view), "renders");
                    pending.add(new Rendering(view, controller.name()));
                }
            }
        }

        /** Pages that a string constant can mean. A constant that ends in the middle is the start of a GString. */
        private Set<String> named(String string, String viewContext) {
            if (string.isBlank() || string.equals("/") || string.indexOf('\n') >= 0) {
                return Set.of();
            }
            Set<String> found = new TreeSet<>(views.views(Name.literal(string), viewContext));
            found.addAll(views.templates(Name.literal(string), viewContext));
            if (found.isEmpty() && string.indexOf('/') >= 0 && string.length() > 1) {
                found.addAll(views.views(new Name(string, true), viewContext));
                found.addAll(views.templates(new Name(string, true), viewContext));
            }
            return found;
        }

        /**
         * Services, jobs, tests, and other classes can render a page without a controller. They get a direct edge.
         * URL mappings are linked through routes, because their closures always run at boot.
         */
        private void linkClasses() {
            Set<String> readers = new HashSet<>();
            classes.forEach((name, strings) -> {
                if (strings.strings.stream().anyMatch(Run::namesPageSource)) {
                    readers.add(GrailsNames.topLevel(name));
                }
            });
            for (Map.Entry<String, ClassStrings> entry : classes.entrySet()) {
                ClassStrings owner = classes.get(GrailsNames.topLevel(entry.getKey()));
                String artefact = owner == null ? null : owner.artefact();
                if ("Controller".equals(artefact) || "UrlMappings".equals(artefact)) {
                    continue;
                }
                boolean inRequest = "TagLib".equals(artefact) || "Interceptor".equals(artefact);
                String pageContext = inRequest ? Views.ANY_CONTEXT : Views.DETACHED_CONTEXT;
                String node = NodeIds.classNode(entry.getKey());
                for (String string : entry.getValue().strings) {
                    for (String view : named(string, inRequest ? Views.ANY_CONTEXT : "")) {
                        sink.edge(node, viewFiles.get(view), "renders");
                        if (readers.contains(GrailsNames.topLevel(entry.getKey()))) {
                            sink.edge(node, viewFiles.get(view), EdgeKinds.READS);
                        }
                        pending.add(new Rendering(view, pageContext));
                    }
                    linkInlinePage(node, string, pageContext);
                }
            }
        }

        /** Rendering needs neither suffix nor directory. A class with one of them may read the text of the page. */
        private static boolean namesPageSource(String string) {
            return string.contains(".gsp") || string.contains("grails-app/views");
        }

        /** GSP text in a string, as in {@code applyTemplate('<g:panel title="x"/>')}. */
        private void linkInlinePage(String node, String string, String viewContext) {
            if (string.indexOf('<') < 0 || string.indexOf(':') < 0 && !string.contains("layout")) {
                return;
            }
            try {
                linkReferences(node, GspPage.parse(string), viewContext);
            } catch (IllegalArgumentException notAPage) {
                for (TagLib tagLib : tagLibs) {
                    if (string.contains("<" + tagLib.namespace() + ":")) {
                        sink.edge(node, NodeIds.classNode(tagLib.className()), "tag");
                    }
                }
            }
        }

        /** Tags called as methods from controllers and tag libraries: {@code store.badge(...)}. */
        private void linkTagsInClasses() {
            for (Map.Entry<String, ClassStrings> entry : classes.entrySet()) {
                ClassStrings owner = classes.get(GrailsNames.topLevel(entry.getKey()));
                String artefact = owner == null ? null : owner.artefact();
                if (!"Controller".equals(artefact) && !"TagLib".equals(artefact)) {
                    continue;
                }
                Set<String> names = entry.getValue().strings;
                for (TagLib tagLib : tagLibs) {
                    boolean reachable = tagLib.unknownNamespace() || tagLib.namespace().equals("g")
                            || names.contains(tagLib.namespace());
                    if (reachable && !entry.getKey().equals(tagLib.className())
                            && tagLib.tags().stream().anyMatch(names::contains)) {
                        sink.edge(NodeIds.classNode(entry.getKey()), NodeIds.classNode(tagLib.className()), "tag");
                    }
                }
            }
        }

        /** Relative names depend on the controller of the request, so a page is linked once for each context. */
        private void linkPages() {
            for (String view : viewFiles.keySet()) {
                int slash = view.lastIndexOf('/');
                pending.add(new Rendering(view, slash < 0 ? "" : view.substring(0, slash)));
            }
            while (!pending.isEmpty()) {
                Rendering next = pending.remove();
                GspPage page = pages.get(next.page());
                if (page != null && seen.add(next)) {
                    String node = viewFiles.get(next.page());
                    linkReferences(node, page, next.context());
                    if (!page.namesLayout && !Views.isTemplate(next.page()) && !next.page().startsWith("layouts/")
                            && isRequestContext(next.context())) {
                        // The layout comes from a naming convention, a static property, or the configuration.
                        link(node, views.layouts(Name.ANY), next.context());
                    }
                }
            }
        }

        /** Whether a controller, a URL mapping, or a tag renders the page, so that Grails may choose a layout. */
        private boolean isRequestContext(String viewContext) {
            return viewContext.isEmpty() || viewContext.equals(Views.ANY_CONTEXT)
                    || controllers.values().stream().anyMatch(controller -> controller.name().equals(viewContext));
        }

        private void linkReferences(String node, GspPage page, String viewContext) {
            if (page.unknown) {
                link(node, viewFiles.keySet(), viewContext);
                tagLibs.forEach(tagLib -> sink.edge(node, NodeIds.classNode(tagLib.className()), "tag"));
                controllers.values().forEach(controller -> {
                    sink.edge(node, NodeIds.classNode(controller.className()), "include");
                    sink.edge(node, NodeIds.controllerViews(controller.name()), "include");
                });
                return;
            }
            page.templates.forEach(name -> link(node, views.templates(name.lookedUp(), viewContext), viewContext));
            page.views.forEach(name -> link(node, views.views(name.lookedUp(), viewContext), viewContext));
            page.layouts.forEach(name -> link(node, views.layouts(name.lookedUp()), viewContext));
            for (Name name : page.controllers) {
                for (Controller controller : controllers.values()) {
                    if (matches(name, controller.name())) {
                        sink.edge(node, NodeIds.classNode(controller.className()), "include");
                        sink.edge(node, NodeIds.controllerViews(controller.name()), "include");
                    }
                }
            }
            for (GspPage.Tag tag : page.tags) {
                if (tag.namespace().equals("f")) {
                    linkFieldTemplates(node, viewContext);
                }
                for (TagLib tagLib : tagLibs) {
                    if ((tagLib.unknownNamespace() || tagLib.namespace().equals(tag.namespace()))
                            && (tag.name().dynamic() || tagLib.tags().contains(tag.name().text()))) {
                        sink.edge(node, NodeIds.classNode(tagLib.className()), "tag");
                    }
                }
            }
        }

        /** The fields plugin chooses templates by controller, property, and type. */
        private void linkFieldTemplates(String node, String viewContext) {
            Set<String> candidates = new TreeSet<>(views.below("_fields"));
            for (String view : views.paths()) {
                if (Views.isTemplate(view) && view.indexOf('/') != view.lastIndexOf('/')) {
                    candidates.add(view);
                }
            }
            link(node, candidates, viewContext);
        }

        private void link(String node, Collection<String> targets, String viewContext) {
            for (String target : targets) {
                if (!viewFiles.get(target).equals(node)) {
                    sink.edge(node, viewFiles.get(target), "renders");
                }
                pending.add(new Rendering(target, viewContext));
            }
        }

        private static boolean matches(Name name, String controller) {
            return name.dynamic() ? controller.startsWith(name.text()) : controller.equals(name.text());
        }

        private void linkMappings() throws IOException {
            for (Map.Entry<String, ClassStrings> entry : classes.entrySet()) {
                String source = context.classes().get(entry.getKey()).sourceFile();
                if (!"UrlMappings".equals(entry.getValue().artefact())) {
                    continue;
                }
                if (source == null) {
                    linkUnknownMappings(entry.getKey());
                    continue;
                }
                List<UrlMapping> mappings;
                try {
                    mappings = GroovySources.urlMappings(Files.readString(context.layout().repoRoot().resolve(source)));
                } catch (RuntimeException | CharacterCodingException | StackOverflowError e) {
                    sink.unanalyzable(source, "Cannot be parsed: " + e);
                    linkUnknownMappings(entry.getKey());
                    continue;
                }
                for (UrlMapping mapping : mappings) {
                    if (mapping.hasControllerVariable()) {
                        controllers.values().forEach(controller ->
                                linkMapping(entry.getKey(), mapping.forController(controller.name())));
                    } else {
                        linkMapping(entry.getKey(), mapping);
                    }
                }
            }
        }

        /** Any address may lead to any controller or view. */
        private void linkUnknownMappings(String mappingsClass) {
            String route = NodeIds.httpRoute("*", "/**");
            sink.edge(route, NodeIds.classNode(mappingsClass), "mapping");
            link(route, viewFiles.keySet(), "");
            for (Controller controller : controllers.values()) {
                sink.edge(route, NodeIds.classNode(controller.className()), "mapping");
                sink.edge(route, NodeIds.controllerViews(controller.name()), "mapping");
            }
            for (Map.Entry<String, ClassStrings> entry : classes.entrySet()) {
                if (context.classes().get(entry.getKey()).testClass()
                        && entry.getValue().strings.stream().anyMatch(text -> text.contains("/"))) {
                    sink.edge(NodeIds.classNode(entry.getKey()), route, "http");
                }
            }
        }

        private void linkMapping(String mappingsClass, UrlMapping mapping) {
            String route = NodeIds.httpRoute(mapping.method(), mapping.pattern());
            sink.edge(route, NodeIds.classNode(mappingsClass), "mapping");
            if (mapping.controller() != null) {
                for (Controller controller : controllers.values()) {
                    if (matches(mapping.controller(), controller.name())) {
                        sink.edge(route, NodeIds.classNode(controller.className()), "mapping");
                        sink.edge(route, NodeIds.controllerViews(controller.name()), "mapping");
                    }
                }
            }
            if (mapping.view() != null) {
                link(route, views.views(mapping.view(), ""), "");
            }
            for (Map.Entry<String, ClassStrings> entry : classes.entrySet()) {
                if (context.classes().get(entry.getKey()).testClass()
                        && entry.getValue().strings.stream().anyMatch(mapping::matches)) {
                    sink.edge(NodeIds.classNode(entry.getKey()), route, "http");
                }
            }
        }

        private void linkBeans() throws IOException {
            Map<String, Set<String>> beans = new TreeMap<>();
            for (Map.Entry<String, ClassStrings> entry : classes.entrySet()) {
                String name = entry.getKey();
                if (context.classes().get(name).testClass()) {
                    continue;
                }
                if ("Service".equals(entry.getValue().artefact())) {
                    addBean(beans, GrailsNames.propertyName(GrailsNames.shortName(name)), name);
                }
                entry.getValue().annotations.forEach((annotation, value) -> {
                    if (annotation.startsWith("Lorg/springframework/stereotype/")
                            || annotation.equals("Ljakarta/inject/Named;")) {
                        addBean(beans, value.isEmpty()
                                ? GrailsNames.propertyName(GrailsNames.shortName(name)) : value, name);
                    }
                });
            }
            readResources(beans);
            for (Map.Entry<String, ClassStrings> entry : classes.entrySet()) {
                Set<String> names = new TreeSet<>(entry.getValue().properties);
                names.addAll(entry.getValue().strings);
                names.retainAll(beans.keySet());
                for (String bean : names) {
                    for (String type : beans.get(bean)) {
                        if (!type.equals(entry.getKey())) {
                            sink.edge(NodeIds.classNode(entry.getKey()), NodeIds.classNode(type), "bean-name");
                        }
                    }
                }
            }
        }

        private void readResources(Map<String, Set<String>> beans) throws IOException {
            Path file = context.layout().projectDir().resolve("grails-app/conf/spring/resources.groovy");
            if (!Files.isRegularFile(file)) {
                return;
            }
            try {
                GroovySources.beans(Files.readString(file)).forEach((bean, type) -> {
                    String shortName = type.substring(type.lastIndexOf('.') + 1);
                    classes.keySet().stream()
                            .filter(name -> GrailsNames.shortName(name).equals(shortName))
                            .forEach(name -> addBean(beans, bean, name));
                });
            } catch (RuntimeException | CharacterCodingException | StackOverflowError e) {
                sink.unanalyzable(context.relativize(file), "Cannot be parsed: " + e);
            }
        }

        private static void addBean(Map<String, Set<String>> beans, String bean, String type) {
            beans.computeIfAbsent(bean, key -> new TreeSet<>()).add(type);
        }
    }
}
