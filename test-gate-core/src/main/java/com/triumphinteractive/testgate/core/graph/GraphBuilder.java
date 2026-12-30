package com.triumphinteractive.testgate.core.graph;

import com.triumphinteractive.testgate.core.ProjectLayout;
import com.triumphinteractive.testgate.core.json.Digests;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.objectweb.asm.Opcodes;

/** Builds the static graph from compiled classes and the contributors of the enabled adapters. */
public final class GraphBuilder {

    private static final Set<String> DOCUMENT_NAMES =
            Set.of("LICENSE", "NOTICE", ".gitignore", ".gitattributes", ".editorconfig");
    private static final List<String> DOCUMENT_SUFFIXES = List.of(".md", ".adoc");
    private static final Set<String> BUILD_FILES =
            Set.of("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts");

    private static final Pattern LIFECYCLE =
            Pattern.compile("default-(?:init|destroy)-method\\s*=\\s*[\"']([^\"']*)");

    private final ProjectLayout layout;
    private final Path repoRoot;
    private final SortedMap<String, ScannedClass> scanned = new TreeMap<>();
    private final SortedMap<String, SortedMap<String, ScannedClass>> copies = new TreeMap<>();
    private final Set<String> different = new HashSet<>();
    /** Name of a {@code package-info} or {@code module-info} to its definitions by class directory. */
    private final SortedMap<String, SortedMap<String, ScannedClass>> infoClasses = new TreeMap<>();
    private final SortedMap<String, SortedSet<String>> infoSources = new TreeMap<>();
    private final SortedMap<String, ClassInfo> classes = new TreeMap<>();
    private final SortedSet<Edge> edges = new TreeSet<>();
    private final ScannedClass.Budget budget;

    private GraphBuilder(ProjectLayout layout, boolean hasContributors) {
        this.layout = layout;
        this.budget = hasContributors ? new ScannedClass.Budget(64 * 1024 * 1024) : null;
        this.repoRoot = absolute(layout.repoRoot());
    }

    /**
     * Class directories that do not exist are skipped, because Gradle lists one per language.
     *
     * @param commitSha    commit that the classes were compiled from, or {@code null} for a dirty working tree
     * @param contributors those of adapters that the layout does not enable are ignored
     * @throws IOException if a class file is corrupt, or if two directories contain different classes of one name.
     *                     A {@code package-info}, {@code module-info}, or test compiled from the same source can differ
     */
    public static DependencyGraph build(ProjectLayout layout, String commitSha, List<GraphContributor> contributors)
            throws IOException {
        // First, so that an edit during the scan is noticed later.
        return build(layout, commitSha, contributors, SourcesDigest.of(layout));
    }

    /** @param sourcesDigest of the files of the source directories, read before the classes are */
    public static DependencyGraph build(ProjectLayout layout, String commitSha, List<GraphContributor> contributors,
            String sourcesDigest) throws IOException {
        List<GraphContributor> enabled = contributors.stream()
                .filter(contributor -> layout.adapters().contains(contributor.adapter())).toList();
        return new GraphBuilder(layout, !enabled.isEmpty()).build(commitSha, enabled, sourcesDigest);
    }

    private DependencyGraph build(String commitSha, List<GraphContributor> contributors, String sourcesDigest)
            throws IOException {
        SourceIndex mainSources = new SourceIndex(layout.mainSourceDirs());
        for (Path dir : layout.mainClassDirs()) {
            scan(dir, mainSources, false);
        }
        SourceIndex testSources = new SourceIndex(layout.testSourceDirs());
        SortedMap<String, SortedSet<String>> testClasses = new TreeMap<>();
        for (Map.Entry<String, List<Path>> task : layout.testClassDirs().entrySet()) {
            SortedSet<String> names = new TreeSet<>();
            for (Path dir : task.getValue()) {
                names.addAll(scan(dir, testSources, true));
            }
            testClasses.put(task.getKey(), names);
        }

        copies.keySet().retainAll(different);
        copies.forEach((name, all) -> {
            scanned.put(name, all.get(all.firstKey()));
            classes.put(name, TestDefinitions.combine(classes.get(name), all));
        });
        addClassEdges();
        addDocumentEdges();
        SortedSet<String> undecidedTests = new TreeSet<>();
        SortedMap<String, SortedSet<String>> tests = new TreeMap<>();

        SortedSet<String> declared = new TreeSet<>();
        SortedMap<String, SortedSet<String>> unanalyzable = new TreeMap<>();
        SortedMap<String, SortedSet<String>> unknownUsers = new TreeMap<>();
        Sink sink = new Sink(declared, unanalyzable, unknownUsers);
        // Discovery and adapters read one definition by name. Give each compilation a turn and union their results.
        testClasses.keySet().forEach(task -> tests.put(task, new TreeSet<>()));
        for (Map.Entry<Map<String, ScannedClass>, Set<String>> compilation : compilations().entrySet()) {
            Map<String, ScannedClass> view = copies.isEmpty() ? scanned : new TreeMap<>(scanned);
            view.putAll(compilation.getKey());
            // Another task never sees these classes together, so they say nothing about its tests.
            for (String task : compilation.getValue()) {
                addTests(view, task, testClasses.get(task), tests, undecidedTests);
            }
            Context context = new Context(view);
            for (GraphContributor contributor : contributors) {
                contributor.contribute(context, sink);
            }
        }
        tests.replaceAll((task, names) -> Collections.unmodifiableSortedSet(names));
        Set<String> confirmed = new HashSet<>();
        tests.values().forEach(names -> names.stream().filter(name -> !undecidedTests.contains(name))
                .forEach(name -> confirmed.add(name.replace('.', '/'))));
        LocalTestDouble.narrow(scanned, classes, confirmed, edges, different);
        return new DependencyGraph(
                commitSha,
                sourcesDigest,
                Collections.unmodifiableSortedMap(classes),
                Collections.unmodifiableSortedSet(edges),
                Collections.unmodifiableSortedMap(tests),
                Collections.unmodifiableSortedSet(undecidedTests),
                Collections.unmodifiableSortedSet(declared),
                joined(unanalyzable),
                joined(unknownUsers),
                calledNames());
    }

    private SortedSet<String> calledNames() throws IOException {
        SortedSet<String> names = DynamicCalls.names(definitions());
        for (List<Path> dirs : List.of(layout.mainResourceDirs(), layout.testResourceDirs())) {
            for (Path dir : dirs) {
                if (Files.isDirectory(dir)) {
                    for (Path file : FileTrees.regularFiles(dir, found -> found.toString().endsWith(".xml"))) {
                        // Spring calls these methods of every bean that has them, also private ones.
                        LIFECYCLE.matcher(Files.readString(file, StandardCharsets.ISO_8859_1)).results()
                                .flatMap(found -> Arrays.stream(found.group(1).split("[,;\\s]+")))
                                .filter(name -> !name.isEmpty()).forEach(names::add);
                    }
                }
            }
        }
        return Collections.unmodifiableSortedSet(names);
    }

    private static SortedMap<String, String> joined(SortedMap<String, SortedSet<String>> reasons) {
        SortedMap<String, String> result = new TreeMap<>();
        reasons.forEach((file, texts) -> result.put(file, String.join("; ", texts)));
        return Collections.unmodifiableSortedMap(result);
    }

    private SortedSet<String> scan(Path dir, SourceIndex sources, boolean testClass) throws IOException {
        SortedSet<String> names = new TreeSet<>();
        if (Files.notExists(dir)) {
            return names;
        }
        if (!Files.isDirectory(dir)) {
            throw new IOException("Not a class directory: " + dir);
        }
        Path root = absolute(dir);
        // Without the multi-release variants in META-INF. Nothing maps to their sources, so a change to those escalates.
        List<Path> files = FileTrees.regularFiles(root, file -> file.toString().endsWith(".class")
                && !forwardSlashes(root.relativize(file)).startsWith("META-INF/")).stream().sorted().toList();
        // Reading is most of the work and independent for each file. Everything after it happens in the sorted order.
        Object[] read = new Object[files.size()];
        IntStream.range(0, read.length).parallel().forEach(i -> {
            try {
                read[i] = ScannedClass.read(files.get(i), budget);
            } catch (IOException e) {
                read[i] = e;
            }
        });
        Map<String, ScannedClass> sameOutput = new HashMap<>();
        for (Object result : read) {
            if (result instanceof ScannedClass type) {
                sameOutput.put(type.name, type);
            }
        }
        sameOutput.values().forEach(type -> type.addClosuresOfAnnotations(sameOutput::get));
        for (int i = 0; i < read.length; i++) {
            if (read[i] instanceof IOException failure) {
                throw failure;
            }
            Path file = files.get(i);
            String path = forwardSlashes(root.relativize(file));
            ScannedClass type = (ScannedClass) read[i];
            if (!path.equals(type.name + ".class")) {
                throw new IOException("Class " + type.name + " is in the wrong file: " + file);
            }
            names.add(type.name);
            if (isInfoClass(type.name)) {
                addInfoClass(type, root, sources, testClass);
                continue;
            }
            ScannedClass other = scanned.get(type.name);
            if (other != null) {
                if (!other.file.equals(file)) {
                    ClassInfo known = classes.get(type.name);
                    boolean same = Files.mismatch(other.file, file) == -1;
                    if (testClass && known.testClass() && known.sourceFile() != null
                            && repoRoot.resolve(known.sourceFile()).equals(sources.find(type.name, type.sourceName))) {
                        SortedMap<String, ScannedClass> all = copies.computeIfAbsent(type.name, key -> new TreeMap<>());
                        addCopy(all, other);
                        addCopy(all, type);
                        if (!same) {
                            different.add(type.name);
                        }
                    } else if (!same) {
                        throw collision(other, type);
                    }
                }
                continue;
            }
            scanned.put(type.name, type);
            SortedSet<String> supertypes = supertypes(type);
            Path source = sources.find(type.name, type.sourceName);
            classes.put(type.name, new ClassInfo(
                    type.name,
                    source == null || !source.startsWith(repoRoot) ? null : forwardSlashes(repoRoot.relativize(source)),
                    type.shapeDigest,
                    Collections.unmodifiableSortedMap(type.methodDigests),
                    Collections.unmodifiableSortedSet(supertypes),
                    Collections.unmodifiableSortedSet(type.annotations),
                    (type.access & Opcodes.ACC_INTERFACE) != 0,
                    testClass,
                    (type.access & Opcodes.ACC_ABSTRACT) != 0,
                    Collections.unmodifiableSortedSet(type.spockFeatures), type.concreteShapeDigest,
                    testClass || !type.fieldAnnotations.isEmpty()
                            ? Collections.unmodifiableSortedSet(type.fields) : Collections.emptySortedSet(),
                    type.memberDigest()));
        }
        return names;
    }

    /** Treat the Java and Groovy outputs of a task together, including for inherited tests. Each has its tasks. */
    private Map<Map<String, ScannedClass>, Set<String>> compilations() {
        if (copies.isEmpty()) {
            return Map.of(Map.of(), layout.testClassDirs().keySet());
        }
        Map<String, Map<String, ScannedClass>> byOutput = new TreeMap<>();
        copies.forEach((name, all) -> all.forEach((output, type) ->
                byOutput.computeIfAbsent(output, key -> new TreeMap<>()).put(name, type)));
        Map<Map<String, ScannedClass>, Set<String>> views = new LinkedHashMap<>();
        for (Map.Entry<String, List<Path>> task : layout.testClassDirs().entrySet()) {
            List<Map<String, ScannedClass>> outputs = task.getValue().stream().map(GraphBuilder::absolute)
                    .map(this::label).sorted().filter(byOutput::containsKey).map(byOutput::get).toList();
            Map<String, ScannedClass> together = new TreeMap<>();
            outputs.forEach(output -> output.forEach(together::putIfAbsent));
            if (outputs.isEmpty()) {
                views.computeIfAbsent(together, key -> new TreeSet<>()).add(task.getKey());
            }
            for (Map<String, ScannedClass> output : outputs) {
                Map<String, ScannedClass> view = new TreeMap<>(together);
                view.putAll(output);
                views.computeIfAbsent(view, key -> new TreeSet<>()).add(task.getKey());
            }
        }
        return views;
    }

    private String label(Path dir) {
        if (dir.startsWith(repoRoot)) {
            return "project/" + forwardSlashes(repoRoot.relativize(dir));
        }
        return "external/" + layout.testClassDirs().entrySet().stream()
                .filter(task -> task.getValue().stream().map(GraphBuilder::absolute).anyMatch(dir::equals))
                .map(Map.Entry::getKey).toList() + "/" + dir.getFileName();
    }

    private void addCopy(SortedMap<String, ScannedClass> all, ScannedClass type) throws IOException {
        Path dir = type.file;
        int depth = Path.of(type.name + ".class").getNameCount();
        for (int i = 0; i < depth; i++) {
            dir = dir.getParent();
        }
        ScannedClass previous = all.putIfAbsent(label(dir), type);
        if (previous != null && !previous.file.equals(type.file) && Files.mismatch(previous.file, type.file) != -1) {
            throw collision(previous, type);
        }
    }

    private static IOException collision(ScannedClass first, ScannedClass second) {
        return new IOException("Different classes with the same name: " + first.file + " and " + second.file + ". The "
                + "test gate knows a class by its name alone, so it cannot tell which of the two a test runs. If one is "
                + "left from an earlier build, run clean. Otherwise rename one, or take its project off the class path "
                + "of the gated test tasks.");
    }

    private static boolean isInfoClass(String name) {
        return name.equals("module-info") || name.substring(name.lastIndexOf('/') + 1).equals("package-info");
    }

    /** Each source set can have its own. The digest names the directories, so that a swap is a change too. */
    private void addInfoClass(ScannedClass type, Path dir, SourceIndex sources, boolean testClass) throws IOException {
        SortedMap<String, ScannedClass> definitions = infoClasses.computeIfAbsent(type.name, key -> new TreeMap<>());
        String place = dir.startsWith(repoRoot) ? forwardSlashes(repoRoot.relativize(dir))
                : forwardSlashes(dir.subpath(Math.max(0, dir.getNameCount() - 2), dir.getNameCount()));
        ScannedClass other = definitions.putIfAbsent(place, type);
        if (other != null && Files.mismatch(other.file, type.file) != -1) {
            throw new IOException("Different classes with the same name: " + other.file + " and " + type.file);
        }
        scanned.putIfAbsent(type.name, type);
        SortedSet<String> files = infoSources.computeIfAbsent(type.name, key -> new TreeSet<>());
        for (Path source : sources.findAll(type.name, type.sourceName)) {
            if (source.startsWith(repoRoot)) {
                files.add(forwardSlashes(repoRoot.relativize(source)));
            }
        }

        StringBuilder shapes = new StringBuilder();
        SortedMap<String, String> methods = new TreeMap<>();
        SortedSet<String> supertypes = new TreeSet<>();
        SortedSet<String> annotations = new TreeSet<>();
        definitions.forEach((from, definition) -> {
            shapes.append(from).append('\n').append(definition.shapeDigest).append('\n');
            definition.methodDigests.forEach((method, digest) -> methods.merge(method, digest, String::concat));
            supertypes.addAll(supertypes(definition));
            annotations.addAll(definition.annotations);
        });
        ClassInfo known = classes.get(type.name);
        classes.put(type.name, new ClassInfo(
                type.name,
                files.isEmpty() ? null : files.first(),
                Digests.sha256(shapes.toString().getBytes(StandardCharsets.UTF_8)),
                Collections.unmodifiableSortedMap(methods),
                Collections.unmodifiableSortedSet(supertypes),
                Collections.unmodifiableSortedSet(annotations),
                (type.access & Opcodes.ACC_INTERFACE) != 0,
                testClass && (known == null || known.testClass()), false, new TreeSet<>(), null, new TreeSet<>()));
    }

    private static SortedSet<String> supertypes(ScannedClass type) {
        SortedSet<String> supertypes = new TreeSet<>(type.interfaces);
        if (type.superName != null) {
            supertypes.add(type.superName);
        }
        return supertypes;
    }

    private void addClassEdges() {
        infoSources.forEach((name, files) -> files.stream().skip(1).forEach(file ->
                edges.add(new Edge(NodeIds.classNode(name), NodeIds.fileNode(file), EdgeKinds.SOURCE))));
        List<ScannedClass> definitions = definitions();
        infoClasses.values().forEach(all -> definitions.addAll(all.values()));
        for (ScannedClass type : definitions) {
            String source = NodeIds.classNode(type.name);
            Set<String> supertypes = different.contains(type.name)
                    ? supertypes(type) : classes.get(type.name).supertypes();
            for (String member : type.suiteMembers) {
                if (isOther(type, member)) {
                    edges.add(new Edge(source, NodeIds.classNode(member), EdgeKinds.SUITE_MEMBER));
                }
            }
            for (String used : type.uses) {
                if (isOther(type, used)) {
                    edges.add(new Edge(source, NodeIds.classNode(used), EdgeKinds.TYPE));
                    edges.add(new Edge(source, NodeIds.dispatch(used), EdgeKinds.DISPATCH));
                }
            }
            for (String supertype : supertypes) {
                if (isOther(type, supertype)) {
                    edges.add(new Edge(source, NodeIds.classNode(supertype), EdgeKinds.SUPERTYPE));
                    String dispatch = NodeIds.dispatch(supertype);
                    edges.add(new Edge(dispatch, source, EdgeKinds.SUBTYPE));
                    edges.add(new Edge(dispatch, NodeIds.dispatch(type.name), EdgeKinds.SUBTYPE));
                }
            }
            for (String implemented : type.implemented) {
                if (isOther(type, implemented)) {
                    edges.add(new Edge(NodeIds.dispatch(implemented), source, EdgeKinds.LAMBDA));
                }
            }
            for (String related : type.nest) {
                // A nested implementation is reached through the dispatch node. An edge would join it to its siblings.
                if (isOther(type, related) && !type.uses.contains(related) && !supertypes.contains(related)
                        && !isSubtype(related, type.name)) {
                    edges.add(new Edge(source, NodeIds.classNode(related), EdgeKinds.NEST));
                }
            }
            for (String string : type.strings) {
                // "a.B" and "a/B", but not the mixed form "a/b.C".
                String name = string.indexOf('/') < 0 ? string.replace('.', '/') : string;
                if (isOther(type, name)) {
                    edges.add(new Edge(source, NodeIds.classNode(name), EdgeKinds.NAME));
                }
            }
            String packageInfo = type.name.substring(0, type.name.lastIndexOf('/') + 1) + "package-info";
            if (isOther(type, packageInfo)) {
                edges.add(new Edge(source, NodeIds.classNode(packageInfo), EdgeKinds.PACKAGE));
            }
            Set<String> named = ClassReaders.namedBy(type);
            if (ClassReaders.usedBy(type, named, classes.get(type.name).testClass())) {
                edges.add(new Edge(source, NodeIds.PROJECT_CLASSES, EdgeKinds.SCANS));
            }
            if (ProcessStarters.usedBy(type, named)) {
                edges.add(new Edge(source, NodeIds.PROCESSES, EdgeKinds.STARTS));
            }
            if (TypeInspectors.usedBy(type, named)) {
                edges.add(new Edge(source, NodeIds.TYPES, EdgeKinds.INSPECTS));
            }
            if (type.listsNestedTypes) {
                edges.add(new Edge(source, NodeIds.NESTED_TYPES, EdgeKinds.INSPECTS));
            }
        }
    }

    private List<ScannedClass> definitions() {
        List<ScannedClass> definitions = new ArrayList<>(scanned.values());
        copies.values().forEach(all -> all.values().stream().skip(1).forEach(definitions::add));
        return definitions;
    }

    private boolean isOther(ScannedClass type, String name) {
        return !type.name.equals(name) && scanned.containsKey(name);
    }

    private boolean isSubtype(String name, String ancestor) {
        return isSubtype(name, ancestor, new HashSet<>());
    }

    private boolean isSubtype(String name, String ancestor, Set<String> visited) {
        ClassInfo info = classes.get(name);
        return info != null && visited.add(name) && !different.contains(name) && info.supertypes().stream()
                .anyMatch(supertype -> supertype.equals(ancestor) || isSubtype(supertype, ancestor, visited));
    }

    /** Documentation is ignored in changes, except by a test class that seems to read it. */
    private void addDocumentEdges() throws IOException {
        SortedMap<String, List<String>> constants = new TreeMap<>();
        for (ScannedClass type : definitions()) {
            if (classes.get(type.name).testClass()) {
                List<String> found = type.strings.stream().filter(GraphBuilder::endsLikeDocument).toList();
                if (!found.isEmpty()) {
                    constants.computeIfAbsent(type.name, key -> new ArrayList<>()).addAll(found);
                }
            }
        }
        if (constants.isEmpty()) {
            return;
        }
        for (Path document : documents()) {
            String name = document.getFileName().toString();
            constants.forEach((type, strings) -> {
                if (strings.stream().anyMatch(string -> endsWith(string, name))) {
                    edges.add(new Edge(NodeIds.classNode(type), NodeIds.fileNode(relativize(document)), EdgeKinds.READS));
                }
            });
        }
    }

    private static boolean endsLikeDocument(String string) {
        return Stream.concat(DOCUMENT_NAMES.stream(), DOCUMENT_SUFFIXES.stream()).anyMatch(end -> endsWith(string, end));
    }

    /** Ignores case, because some file systems do. */
    private static boolean endsWith(String string, String end) {
        return string.toLowerCase(Locale.ROOT).endsWith(end.toLowerCase(Locale.ROOT));
    }

    private List<Path> documents() throws IOException {
        Set<Path> classDirs = new HashSet<>();
        Stream.concat(layout.mainClassDirs().stream(), layout.testClassDirs().values().stream().flatMap(Collection::stream))
                .forEach(dir -> classDirs.add(absolute(dir)));
        List<Path> result = new ArrayList<>();
        Files.walkFileTree(repoRoot, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
                if (dir.equals(repoRoot)) {
                    return FileVisitResult.CONTINUE;
                }
                String name = dir.getFileName().toString();
                boolean buildOutput = name.equals(".gradle") || classDirs.contains(dir)
                        || (name.equals("build") && (dir.getParent().equals(absolute(layout.projectDir()))
                                || BUILD_FILES.stream().anyMatch(file -> Files.exists(dir.resolveSibling(file)))));
                // A nested directory with a .git entry is a submodule or another worktree, not part of this tree.
                boolean git = name.equals(".git") || Files.exists(dir.resolve(".git"));
                return buildOutput || git ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                String name = file.getFileName().toString();
                if (DOCUMENT_NAMES.contains(name) || DOCUMENT_SUFFIXES.stream().anyMatch(name::endsWith)) {
                    result.add(file);
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return result;
    }

    private void addTests(Map<String, ScannedClass> view, String task, SortedSet<String> names,
            SortedMap<String, SortedSet<String>> tests, SortedSet<String> undecidedTests) {
        TestDiscovery.Found result = new TestDiscovery(view).find(names.stream().map(view::get).toList());
        result.containers().forEach((topLevel, containers) -> {
            String test = topLevel.replace('/', '.');
            if (!result.undecided().contains(topLevel)) {
                undecidedTests.remove(test);
            } else if (tests.values().stream().noneMatch(known -> known.contains(test))) {
                undecidedTests.add(test);
            }
            tests.get(task).add(test);
            edges.add(new Edge(NodeIds.testNode(test), NodeIds.classNode(topLevel), EdgeKinds.TEST));
            containers.forEach(container ->
                    edges.add(new Edge(NodeIds.testNode(test), NodeIds.classNode(container), EdgeKinds.TEST)));
        });
    }

    private String relativize(Path file) {
        Path path = absolute(file);
        if (!path.startsWith(repoRoot) || path.equals(repoRoot)) {
            throw new IllegalArgumentException("Not in the repository: " + file);
        }
        return forwardSlashes(repoRoot.relativize(path));
    }

    private static Path absolute(Path path) {
        return path.toAbsolutePath().normalize();
    }

    private static String forwardSlashes(Path path) {
        return path.toString().replace('\\', '/');
    }

    private final class Context implements GraphContext {

        private final Map<String, ScannedClass> view;

        Context(Map<String, ScannedClass> view) {
            this.view = view;
        }

        @Override
        public ProjectLayout layout() {
            return layout;
        }

        @Override
        public SortedMap<String, ClassInfo> classes() {
            return Collections.unmodifiableSortedMap(classes);
        }

        @Override
        public byte[] classBytes(String internalName) {
            ScannedClass type = view.get(internalName);
            if (type == null) {
                throw new IllegalArgumentException("Not a project class: " + internalName);
            }
            try {
                return type.classBytes();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        @Override
        public String relativize(Path file) {
            return GraphBuilder.this.relativize(file);
        }
    }

    private final class Sink implements GraphSink {

        private final SortedSet<String> declared;
        private final SortedMap<String, SortedSet<String>> unanalyzable;
        private final SortedMap<String, SortedSet<String>> unknownUsers;

        Sink(SortedSet<String> declared, SortedMap<String, SortedSet<String>> unanalyzable,
                SortedMap<String, SortedSet<String>> unknownUsers) {
            this.declared = declared;
            this.unanalyzable = unanalyzable;
            this.unknownUsers = unknownUsers;
        }

        /** Drops an edge with a class that is not part of the project, because such a class never changes. */
        @Override
        public void edge(String source, String target, String kind) {
            if (kind.isBlank()) {
                throw new IllegalArgumentException("Edge without a kind: " + source + " -> " + target);
            }
            boolean known = isKnown(source) & isKnown(target);
            if (known) {
                edges.add(new Edge(source, target, kind));
            }
        }

        private boolean isKnown(String node) {
            for (String prefix : List.of(NodeIds.CLASS, NodeIds.DISPATCH)) {
                if (node.startsWith(prefix)) {
                    return scanned.containsKey(node.substring(prefix.length()));
                }
            }
            if (node.startsWith(NodeIds.FILE)) {
                checkPath(node.substring(NodeIds.FILE.length()));
            } else if (!node.startsWith(NodeIds.TEST) && !node.startsWith(NodeIds.ROUTE)) {
                throw new IllegalArgumentException("Unknown kind of node: " + node);
            }
            return true;
        }

        @Override
        public void file(String repoRelativePath) {
            declared.add(checkPath(repoRelativePath));
        }

        @Override
        public void unanalyzable(String repoRelativePath, String reason) {
            unanalyzable.computeIfAbsent(checkPath(repoRelativePath), key -> new TreeSet<>()).add(reason);
        }

        @Override
        public void unknownUsers(String repoRelativePath, String reason) {
            unknownUsers.computeIfAbsent(checkPath(repoRelativePath), key -> new TreeSet<>()).add(reason);
        }

        /** A path in another form would silently never match a changed file. */
        private String checkPath(String path) {
            List<String> parts = Arrays.asList(path.split("/", -1));
            if (path.contains("\\") || path.matches("[A-Za-z]:.*")
                    || parts.contains("") || parts.contains(".") || parts.contains("..")) {
                throw new IllegalArgumentException("Not a repository-relative path with forward slashes: " + path);
            }
            return path;
        }
    }
}
