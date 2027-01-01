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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Links GSP files, layouts, tag libraries, URL mappings, and beans that are injected by name. */
public final class GrailsGraphContributor implements GraphContributor {

    static final String ADAPTER = "grails";
    private static final Path VIEWS = Path.of("grails-app", "views");
    private static final String NO_CLASS = "The page has no precompiled class";
    private static final String OTHER_SOURCE = "The precompiled class does not belong to the current source";
    private static final Pattern NO_NAME = Pattern.compile("[/.\\s]*");
    private static final Pattern PLACEHOLDER = Pattern.compile("[%{]");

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
        /** View to the nodes of its files and what is in them: a plugin can have a page that the project replaces. */
        private final Map<String, Map<String, GspPage>> pages = new TreeMap<>();
        private final Map<String, Controller> controllers = new TreeMap<>();
        private final List<TagLib> tagLibs = new ArrayList<>();
        private final Map<Rendering, Set<String>> references = new HashMap<>();
        private CompiledViews compiled;
        private Views views;

        Run(GraphContext context, GraphSink sink) {
            this.context = context;
            this.sink = sink;
            this.viewsDirectory = context.layout().projectDir().resolve(VIEWS);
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
            linkReadPages();
            linkTagsInClasses();
            linkMappings();
            linkPages();
            linkBeans();
        }

        private void readPages() throws IOException {
            readPages(viewsDirectory);
            for (Path directory : context.layout().mainResourceDirs()) {
                if (directory.endsWith(VIEWS) && !directory.equals(viewsDirectory)) {
                    readPages(directory);
                }
            }
            views = new Views(pages.keySet());
        }

        private void readPages(Path directory) throws IOException {
            if (!Files.isDirectory(directory)) {
                return;
            }
            List<Path> files;
            try (Stream<Path> walk = Files.walk(directory)) {
                files = walk.filter(Files::isRegularFile).sorted().toList();
            }
            for (Path file : files) {
                String path = directory.relativize(file).toString().replace('\\', '/');
                if (path.endsWith(".gsp")) {
                    readPage(file, path.substring(0, path.length() - 4), directory.equals(viewsDirectory));
                } else {
                    sink.unanalyzable(context.relativize(file), "Only GSP views are supported");
                }
            }
        }

        private void readPage(Path file, String view, boolean own) throws IOException {
            String path = context.relativize(file);
            String node = NodeIds.fileNode(path);
            sink.file(path);
            byte[] source = Files.readAllBytes(file);
            String checksum = Digests.sha256(source);
            String problem = own ? linkCompiledPage(view, node, checksum) : linkPluginPage(view, node, checksum);
            if (problem != null) {
                sink.unanalyzable(path, problem);
            }
            GspPage page;
            try {
                page = GspPage.parse(new String(source, StandardCharsets.UTF_8));
            } catch (RuntimeException | StackOverflowError e) {
                sink.unanalyzable(path, "Cannot be parsed: " + e);
                page = GspPage.unknown();
            }
            pages.computeIfAbsent(view, name -> new TreeMap<>()).put(node, page);
        }

        /** @return why the compiled page cannot be used, or {@code null} */
        private String linkCompiledPage(String view, String node, String checksum) {
            if (!compiled.manifestFound()) {
                return "No gsp/views.properties in the production class directories";
            }
            Set<String> mappings = compiled.classesOfApplication(view);
            if (mappings.size() > 1) {
                mappings.stream().filter(context.classes()::containsKey).forEach(page -> linkCompiledPage(page, node));
                return "Conflicting application gsp/views.properties mappings for " + view + ".gsp: "
                        + String.join(", ", mappings);
            }
            if (mappings.isEmpty()) {
                return NO_CLASS;
            }
            String page = mappings.iterator().next();
            if (!context.classes().containsKey(page)) {
                return NO_CLASS;
            }
            linkCompiledPage(page, node);
            return checksum.equals(CompiledViews.sourceChecksum(context.classBytes(page))) ? null : OTHER_SOURCE;
        }

        /**
         * Nothing says which manifest belongs to the directory of the page. If two plugins have a page of one name, the
         * class with the checksum of the file is the one, and two equal files are both linked to both classes.
         */
        private String linkPluginPage(String view, String node, String checksum) {
            List<String> compiledPages = compiled.classesOfPlugins(view).stream()
                    .filter(context.classes()::containsKey).toList();
            List<String> same = compiledPages.stream()
                    .filter(page -> checksum.equals(CompiledViews.sourceChecksum(context.classBytes(page)))).toList();
            same.forEach(page -> linkCompiledPage(page, node));
            return !same.isEmpty() ? null : compiledPages.isEmpty() ? NO_CLASS : OTHER_SOURCE;
        }

        private void linkCompiledPage(String page, String node) {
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
        }

        private void findArtefacts() {
            for (Map.Entry<String, ClassStrings> entry : classes.entrySet()) {
                String name = entry.getKey();
                String artefact = entry.getValue().artefact();
                if (artefact == null || context.classes().get(name).testClass()) {
                    continue;
                }
                // Grails discovers artefacts by convention. With this edge, the selector treats an added or deleted
                // artefact like a class that is named in a string.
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

        private ClassStrings withInherited(String name) {
            return ClassStrings.merge(family(name).stream().map(classes::get).filter(Objects::nonNull).toList());
        }

        /** The class with its closures, project base classes, and project traits. */
        private Set<String> family(String name) {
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
            return names;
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
                    Set<String> exact = named(string, false, controller.name(), controller.name());
                    found.addAll(exact);
                    if (exact.isEmpty() || controller.strings().joinsTexts() || isStart(string, controller.strings())) {
                        found.addAll(named(string, true, controller.name(), controller.name()));
                    }
                    found.addAll(views.layouts(Name.literal(string)));
                    linkInlinePage(route, string, controller.name());
                }
                render(route, found, controller.name());
            }
        }

        /**
         * Pages that a string constant can mean.
         *
         * @param start the constant is only the start of the name. One without any letter, such as {@code //} or
         *              {@code ../}, does not say of which. A placeholder of a format ends it
         */
        private Set<String> named(String string, boolean start, String viewContext, String templateContext) {
            if (string.isBlank() || string.indexOf('\n') >= 0) {
                return Set.of();
            }
            if (start && string.indexOf('/') < 0) {
                return Set.of();
            }
            Name name = start ? new Name(PLACEHOLDER.split(string, 2)[0], true) : Name.literal(string);
            if (NO_NAME.matcher(name.text()).matches()) {
                return Set.of();
            }
            Set<String> found = new TreeSet<>(views.views(name, viewContext));
            found.addAll(views.templates(name, templateContext));
            return found;
        }

        /** Whether the constant alone shows that something follows: also a directory of views, for a file in it. */
        private static boolean isStart(String string, ClassStrings owner) {
            return string.endsWith("/") || owner.starts.contains(string)
                    || string.contains("grails-app/views") && !string.endsWith(".gsp");
        }

        /**
         * Services, jobs, tests, and other classes can render a page without a controller. They get a direct edge.
         * URL mappings are linked through routes, because their closures always run at boot.
         *
         * <p>Most strings with a slash are addresses. One is taken for the start of the name of a page if the code
         * shows that it continues, or if the class renders or reads pages itself and no page has this name. In a class
         * that puts texts together, any string may be a start. If this is the only reason, the edge has its own kind.
         */
        private void linkClasses() {
            Set<String> readers = new HashSet<>();
            classes.forEach((name, strings) -> {
                if (strings.strings.stream().anyMatch(Run::namesPageSource)) {
                    readers.add(GrailsNames.topLevel(name));
                }
            });
            Map<String, Boolean> renderers = new HashMap<>();
            Map<String, Boolean> joining = new HashMap<>();
            for (Map.Entry<String, ClassStrings> entry : classes.entrySet()) {
                String topLevel = GrailsNames.topLevel(entry.getKey());
                ClassStrings owner = classes.get(topLevel);
                String artefact = owner == null ? null : owner.artefact();
                if (hasRoutes(topLevel)) {
                    continue;
                }
                boolean interceptor = "Interceptor".equals(artefact);
                boolean inRequest = interceptor || "TagLib".equals(artefact);
                boolean reads = readers.contains(topLevel);
                boolean renders = renderers.computeIfAbsent(topLevel, name -> reads || family(name).stream()
                        .map(classes::get).anyMatch(member -> member != null
                                && (member.namesPageArgument() || !inRequest && member.usesPageTypes())));
                boolean joins = joining.computeIfAbsent(topLevel, name -> family(name).stream()
                        .map(classes::get).anyMatch(member -> member != null && member.joinsTexts()));
                String pageContext = inRequest ? Views.ANY_CONTEXT : Views.DETACHED_CONTEXT;
                // Only templates are relative to the controller in a tag library: it includes a view by its address.
                String viewContext = interceptor && renders ? Views.ANY_CONTEXT : "";
                String templateContext = inRequest && renders ? Views.ANY_CONTEXT : "";
                String node = NodeIds.classNode(entry.getKey());
                Set<String> found = new TreeSet<>();
                Set<String> possible = new TreeSet<>();
                for (String string : entry.getValue().strings) {
                    Set<String> exact = named(string, false, viewContext, templateContext);
                    found.addAll(exact);
                    boolean start = isStart(string, entry.getValue());
                    if (start || renders && (joins || exact.isEmpty())) {
                        found.addAll(named(string, true, viewContext, templateContext));
                    } else if (joins) {
                        possible.addAll(named(string, true, viewContext, templateContext));
                    }
                    linkInlinePage(node, string, pageContext);
                }
                for (String view : found) {
                    linkPage(node, view);
                    if (reads) {
                        linkFiles(node, view, EdgeKinds.READS);
                    }
                }
                possible.removeAll(found);
                possible.forEach(view -> linkFiles(node, view, EdgeKinds.MAY_RENDER));
                if (renders) {
                    render(node, found, pageContext);
                }
            }
        }

        /**
         * Controllers and URL mappings find the pages that they render through routes, but the route of a controller does
         * not say whether it also reads the text of a page. A name such as {@code index} in the same class says nothing
         * about that, so only constants count that name the source of a page. If one of them is just a part of the name,
         * for example {@code .gsp}, each constant with a slash may be the rest.
         */
        private void linkReadPages() {
            Map<String, Boolean> onlyParts = new HashMap<>();
            for (Map.Entry<String, ClassStrings> entry : classes.entrySet()) {
                String topLevel = GrailsNames.topLevel(entry.getKey());
                if (!hasRoutes(topLevel)) {
                    continue;
                }
                Controller controller = controllers.get(topLevel);
                String viewContext = controller == null ? "" : controller.name();
                boolean parts = onlyParts.computeIfAbsent(topLevel, name -> unit(name).stream().map(classes::get)
                        .anyMatch(member -> member.strings.stream().filter(Run::namesPageSource)
                                .anyMatch(string -> read(string, member, viewContext).isEmpty())));
                Set<String> found = new TreeSet<>();
                for (String string : entry.getValue().strings) {
                    if (namesPageSource(string) || parts && string.indexOf('/') >= 0) {
                        found.addAll(read(string, entry.getValue(), viewContext));
                    }
                }
                found.forEach(view -> linkFiles(NodeIds.classNode(entry.getKey()), view, EdgeKinds.READS));
            }
        }

        private Set<String> read(String string, ClassStrings owner, String viewContext) {
            Set<String> found = new TreeSet<>(named(string, false, viewContext, viewContext));
            if (found.isEmpty() || owner.joinsTexts() || isStart(string, owner)) {
                found.addAll(named(string, true, viewContext, viewContext));
            }
            return found;
        }

        private boolean hasRoutes(String topLevel) {
            ClassStrings owner = classes.get(topLevel);
            String artefact = owner == null ? null : owner.artefact();
            return "Controller".equals(artefact) || "UrlMappings".equals(artefact);
        }

        /** The class and the classes nested in it. */
        private Set<String> unit(String topLevel) {
            Set<String> names = new TreeSet<>(classes.subMap(topLevel + "$", topLevel + "%").keySet());
            names.add(topLevel);
            return names;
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
                GspPage page = GspPage.parse(string);
                linkTags(node, page);
                render(node, references(page, viewContext), viewContext);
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

        /**
         * Edges of the page itself, with relative names as in the directory of the page. What another request finds for
         * them belongs to whoever renders the page there, see {@link #render}. An edge of the page would lead from
         * each user of a shared page to the pages of all controllers.
         */
        private void linkPages() {
            pages.forEach((view, files) -> files.forEach((node, page) -> {
                linkTags(node, page);
                references(view, directory(view)).forEach(target -> linkPage(node, target));
                render(node, Set.of(view), directory(view));
            }));
        }

        /** Links a class, route, or page to what it renders, and to what these pages refer to only in this context. */
        private void render(String node, Collection<String> starts, String viewContext) {
            starts.forEach(view -> linkPage(node, view));
            Set<String> seen = new HashSet<>(starts);
            Deque<String> open = new ArrayDeque<>(seen);
            while (!open.isEmpty()) {
                String view = open.remove();
                Set<String> linked = references(view, directory(view));
                for (String target : references(view, viewContext)) {
                    if (!linked.contains(target)) {
                        linkPage(node, target);
                    }
                    if (seen.add(target)) {
                        open.add(target);
                    }
                }
            }
        }

        private void linkPage(String node, String view) {
            if (!pages.get(view).containsKey(node)) {
                linkFiles(node, view, "renders");
            }
        }

        private void linkFiles(String node, String view, String kind) {
            pages.get(view).keySet().forEach(file -> sink.edge(node, file, kind));
        }

        private static String directory(String view) {
            int slash = view.lastIndexOf('/');
            return slash < 0 ? "" : view.substring(0, slash);
        }

        /** Pages that a page refers to. Relative names depend on the controller of the request. */
        private Set<String> references(String view, String viewContext) {
            Rendering rendering = new Rendering(view, viewContext);
            Set<String> found = references.get(rendering);
            if (found == null) {
                found = new TreeSet<>();
                boolean namesLayout = true;
                for (GspPage page : pages.get(view).values()) {
                    found.addAll(references(page, viewContext));
                    namesLayout &= page.namesLayout;
                }
                if (!namesLayout && !Views.isTemplate(view) && !view.startsWith("layouts/")
                        && isRequestContext(viewContext)) {
                    // The layout comes from a naming convention, a static property, or the configuration.
                    found.addAll(views.layouts(Name.ANY));
                }
                references.put(rendering, found);
            }
            return found;
        }

        private Set<String> references(GspPage page, String viewContext) {
            Set<String> found = new TreeSet<>();
            if (page.unknown) {
                found.addAll(pages.keySet());
            }
            page.templates.forEach(name -> found.addAll(views.templates(name.lookedUp(), viewContext)));
            page.views.forEach(name -> found.addAll(views.views(name.lookedUp(), viewContext)));
            page.layouts.forEach(name -> found.addAll(views.layouts(name.lookedUp())));
            if (page.tags.stream().anyMatch(tag -> tag.namespace().equals("f"))) {
                found.addAll(views.fieldTemplates(viewContext));
            }
            return found;
        }

        /** Whether a controller, a URL mapping, or a tag renders the page, so that Grails may choose a layout. */
        private boolean isRequestContext(String viewContext) {
            return viewContext.isEmpty() || viewContext.equals(Views.ANY_CONTEXT)
                    || controllers.values().stream().anyMatch(controller -> controller.name().equals(viewContext));
        }

        /** Tag libraries that a page uses, and controllers that it includes. A link runs nothing. */
        private void linkTags(String node, GspPage page) {
            for (Controller controller : controllers.values()) {
                if (page.unknown || page.controllers.stream().anyMatch(name -> matches(name, controller.name()))) {
                    sink.edge(node, NodeIds.classNode(controller.className()), "include");
                    sink.edge(node, NodeIds.controllerViews(controller.name()), "include");
                }
            }
            for (TagLib tagLib : tagLibs) {
                if (page.unknown || page.tags.stream().anyMatch(tag ->
                        (tagLib.unknownNamespace() || tagLib.namespace().equals(tag.namespace()))
                                && (tag.name().dynamic() || tagLib.tags().contains(tag.name().text())))) {
                    sink.edge(node, NodeIds.classNode(tagLib.className()), "tag");
                }
            }
        }

        private static boolean matches(Name name, String controller) {
            return name.dynamic() ? controller.startsWith(name.text()) : controller.equals(name.text());
        }

        private void linkMappings() throws IOException {
            Map<String, Set<String>> testAddresses = new TreeMap<>();
            classes.forEach((name, strings) -> {
                if (context.classes().get(name).testClass()) {
                    for (String string : strings.strings) {
                        String address = UrlMapping.address(string);
                        if (address != null) {
                            testAddresses.computeIfAbsent(address, key -> new TreeSet<>()).add(name);
                        }
                    }
                }
            });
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
                                linkMapping(entry.getKey(), mapping.forController(controller.name()), testAddresses));
                    } else {
                        linkMapping(entry.getKey(), mapping, testAddresses);
                    }
                }
            }
        }

        /** Any address may lead to any controller or view. */
        private void linkUnknownMappings(String mappingsClass) {
            String route = NodeIds.httpRoute("*", "/**");
            sink.edge(route, NodeIds.classNode(mappingsClass), "mapping");
            render(route, pages.keySet(), "");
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

        /** @param testAddresses addresses in the strings of test classes, with these classes */
        private void linkMapping(String mappingsClass, UrlMapping mapping, Map<String, Set<String>> testAddresses) {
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
                render(route, views.views(mapping.view(), ""), "");
            }
            Predicate<String> matches = mapping.addresses();
            testAddresses.forEach((address, tests) -> {
                if (matches.test(address)) {
                    tests.forEach(test -> sink.edge(NodeIds.classNode(test), route, "http"));
                }
            });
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
                // A container gives a bean to its caller by a string or as a property, never as the name of a method.
                entry.getValue().called.stream().filter(name -> !entry.getValue().properties.contains(name))
                        .forEach(names::remove);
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
