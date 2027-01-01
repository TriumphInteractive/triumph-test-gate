package com.triumphinteractive.testgate.grails;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.graph.Edge;
import com.triumphinteractive.testgate.core.graph.GraphContributor;
import com.triumphinteractive.testgate.core.policy.PolicyRuleContributor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

/** Runs against the compiled fixture application {@code test-gate-fixtures/grails-app}. */
class GrailsGraphContributorTest {

    private static final Path FIXTURE = Path.of(System.getProperty("testgate.fixture"));
    private static final String PACKAGE = "class:com/example/store/";
    private static final String VIEWS = "file:grails-app/views/";

    private static CompiledProject graph;

    @TempDir
    Path directory;

    @BeforeAll
    static void contribute() throws IOException {
        graph = new CompiledProject(FIXTURE).contribute();
    }

    private static void assertEdge(String source, String target) {
        assertTrue(graph.hasEdge(source, target), () -> source + " -> " + target + " is missing. From the source: "
                + graph.edges.stream().filter(edge -> edge.source().equals(source)).map(Edge::target).toList());
    }

    private static void assertNoEdge(String source, String target) {
        assertFalse(graph.hasEdge(source, target), source + " -> " + target);
    }

    @Test
    void everyPageIsAnalyzed() throws IOException {
        assertEquals(java.util.Map.of(), graph.unanalyzable);
        try (Stream<Path> walk = Files.walk(FIXTURE.resolve("grails-app/views"))) {
            assertEquals(walk.filter(Files::isRegularFile).count(), graph.files.size());
        }
    }

    @Test
    void precompiledClassesAndTheirClosuresBelongToThePage() {
        assertEdge("class:gsp_grails_app_fixture_product_details_gsp", VIEWS + "product/_details.gsp");
        assertEdge(VIEWS + "product/_details.gsp", "class:gsp_grails_app_fixture_product_details_gsp");
        assertEdge("class:gsp_grails_app_fixture_homeindex_gsp$_run_closure1", VIEWS + "home/index.gsp");
    }

    @Test
    void templatesAreFoundByRelativeAbsoluteAndTmplNames() {
        assertEdge(VIEWS + "product/index.gsp", VIEWS + "product/_row.gsp");
        assertEdge(VIEWS + "product/show.gsp", VIEWS + "product/_details.gsp");
        assertEdge(VIEWS + "order/confirmation.gsp", VIEWS + "order/_summary.gsp");
        assertEdge(VIEWS + "layouts/main.gsp", VIEWS + "shared/_footer.gsp");
        assertEdge(VIEWS + "product/show.gsp", VIEWS + "layouts/main.gsp");
    }

    @Test
    void controllersOwnARouteButHaveNoEdgeToViews() {
        assertTrue(graph.edges.contains(new Edge("route:controller-views/product",
                PACKAGE + "ProductController", "route-owner")));
        assertEdge("route:controller-views/product", VIEWS + "product/show.gsp");
        assertEdge("route:controller-views/order", VIEWS + "order/confirmation.gsp");
        assertNoEdge("route:controller-views/product", VIEWS + "order/form.gsp");
        assertTrue(graph.edges.stream().noneMatch(edge -> edge.source().contains("Controller")
                && !edge.source().contains("Spec") && edge.target().startsWith("file:")));
    }

    @Test
    void aLeafPartialReachesOnlyItsOwnControllerRoute() {
        Set<String> dependents = graph.dependents(VIEWS + "order/_summary.gsp");
        assertTrue(dependents.contains("route:controller-views/order"));
        assertFalse(dependents.contains("route:controller-views/product"));
        assertFalse(dependents.contains(PACKAGE + "OrderController"));
        assertFalse(dependents.contains(PACKAGE + "UrlMappings"));
    }

    @Test
    void layoutsByConventionApplyOnlyToRequests() {
        assertEdge(VIEWS + "notFound.gsp", VIEWS + "layouts/main.gsp");
        assertNoEdge(VIEWS + "shell/frame.gsp", VIEWS + "layouts/main.gsp");
        Set<String> dependents = graph.dependents(VIEWS + "shared/_footer.gsp");
        assertTrue(dependents.contains("route:controller-views/home"));
        assertFalse(dependents.contains(PACKAGE + "PageShellService"));
    }

    @Test
    void tagLibrariesAreLinkedToPagesAndToTheirTemplates() {
        assertEdge(VIEWS + "product/_details.gsp", PACKAGE + "StoreTagLib");
        assertEdge(VIEWS + "product/_row.gsp", PACKAGE + "StoreTagLib");
        assertEdge(VIEWS + "home/index.gsp", PACKAGE + "PanelTagLib");
        assertNoEdge(VIEWS + "home/index.gsp", PACKAGE + "StoreTagLib");
        assertEdge(PACKAGE + "PanelTagLib", VIEWS + "shared/_panel.gsp");
    }

    @Test
    void classesThatRenderWithoutAControllerAreLinkedDirectly() {
        assertEdge(PACKAGE + "ReceiptService", VIEWS + "mail/_receipt.gsp");
        assertEdge(PACKAGE + "PageShellService", VIEWS + "shell/frame.gsp");
        assertEdge(PACKAGE + "PanelTagLibSpec", PACKAGE + "PanelTagLib");
        assertEdge(PACKAGE + "StoreTagLibSpec", PACKAGE + "StoreTagLib");
        assertEdge(PACKAGE + "OrderControllerSpec", VIEWS + "order/confirmation.gsp");
    }

    @Test
    void untypedPropertiesAreLinkedToTheBeanOfThatName() {
        assertEdge(PACKAGE + "OrderService", PACKAGE + "PricingService");
        assertEdge(PACKAGE + "OrderService", PACKAGE + "CatalogService");
        assertEdge(PACKAGE + "OrderController", PACKAGE + "OrderService");
        assertEdge(PACKAGE + "ReceiptSpec", PACKAGE + "ReceiptService");
        assertNoEdge(PACKAGE + "StatusController", PACKAGE + "OrderService");
    }

    @Test
    void mappingsLinkRequestsToControllersAndViews() {
        assertEdge("route:http:*:/products/$sku", PACKAGE + "ProductController");
        assertEdge("route:http:*:/products/$sku", "route:controller-views/product");
        assertEdge("route:http:POST:/orders", PACKAGE + "OrderController");
        assertEdge("route:http:*:/about", VIEWS + "shared/about.gsp");
        assertEdge(PACKAGE + "AboutPageSpec", "route:http:*:/about");
        assertEdge(PACKAGE + "ProductPagesSpec", "route:http:*:/products/$sku");
        assertEdge(PACKAGE + "AdminAccessSpec", "route:http:*:/admin/$action?/$id?(.$format)?");
        assertNoEdge(PACKAGE + "StatusApiSpec", "route:http:*:/about");
    }

    @Test
    void artefactsAreNamedByTheDiscoveryNode() {
        for (String artefact : new String[] {"StatusController", "OrderService", "StoreTagLib", "Product",
                "AccessInterceptor", "UrlMappings"}) {
            assertTrue(graph.edges.contains(new Edge("route:grails-artefacts", PACKAGE + artefact, "name")), artefact);
        }
        assertNoEdge("route:grails-artefacts", PACKAGE + "Money");
    }

    @Test
    void aPageWithoutManifestCannotBeAnalyzed() throws IOException {
        copyFixture();
        Files.delete(directory.resolve("build/gsp-classes/main/gsp/views.properties"));
        CompiledProject project = new CompiledProject(directory).contribute();
        assertEquals(project.files, project.unanalyzable.keySet());
    }

    @Test
    void onlyConflictingApplicationManifestEntriesMakeAPageUnanalyzable() throws IOException {
        copyFixture();
        Path other = Files.createDirectories(directory.resolve("build/classes/java/main/gsp"));
        Files.writeString(other.resolve("views.properties"), """
                /WEB-INF/grails-app/views/product/_details.gsp=gsp_grails_app_fixture_order_summary_gsp
                /WEB-INF/grails-app/views/order/_summary.gsp=gsp_grails_app_fixture_order_summary_gsp
                """);

        CompiledProject project = new CompiledProject(directory).contribute();
        assertEquals(Map.of("grails-app/views/product/_details.gsp",
                "Conflicting application gsp/views.properties mappings for product/_details.gsp: "
                        + "gsp_grails_app_fixture_order_summary_gsp, gsp_grails_app_fixture_product_details_gsp"),
                project.unanalyzable);
        assertTrue(project.hasEdge("class:gsp_grails_app_fixture_order_summary_gsp", VIEWS + "product/_details.gsp"));
        assertTrue(project.hasEdge("class:gsp_grails_app_fixture_product_details_gsp", VIEWS + "product/_details.gsp"));
    }

    @Test
    void missingAndStaleClassesCannotBeAnalyzed() throws IOException {
        copyFixture();
        Files.delete(directory.resolve("build/gsp-classes/main/gsp_grails_app_fixture_order_summary_gsp.class"));
        Files.writeString(directory.resolve("grails-app/views/product/_row.gsp"), "<li>changed</li>");
        Files.writeString(directory.resolve("grails-app/views/product/new.gsp"), "<p>new</p>");
        Files.writeString(directory.resolve("grails-app/views/product/show.gson"), "json {}");
        CompiledProject project = new CompiledProject(directory).contribute();
        assertEquals(Set.of("grails-app/views/order/_summary.gsp", "grails-app/views/product/_row.gsp",
                "grails-app/views/product/new.gsp", "grails-app/views/product/show.gson"),
                project.unanalyzable.keySet());
        assertFalse(project.files.contains("grails-app/views/product/show.gson"));
    }

    @Test
    void aPageThatCannotBeParsedMayIncludeAnything() throws IOException {
        copyFixture();
        Files.writeString(directory.resolve("grails-app/views/order/form.gsp"), "<g:render template=\"x");
        CompiledProject project = new CompiledProject(directory).contribute();
        assertTrue(project.unanalyzable.containsKey("grails-app/views/order/form.gsp"));
        assertTrue(project.hasEdge(VIEWS + "order/form.gsp", VIEWS + "product/_row.gsp"));
        assertTrue(project.hasEdge(VIEWS + "order/form.gsp", PACKAGE + "StoreTagLib"));
    }

    /** The unknown part may be {@code ../product/row}. */
    @Test
    void aPageThatComputesAPartOfAPathMayIncludeEveryTemplate() throws IOException {
        copyFixture();
        Files.writeString(directory.resolve("grails-app/views/order/form.gsp"),
                "<g:render template=\"/shared/${kind}\"/>");
        CompiledProject project = new CompiledProject(directory).contribute();
        assertTrue(project.hasEdge(VIEWS + "order/form.gsp", VIEWS + "shared/_footer.gsp"));
        assertTrue(project.hasEdge(VIEWS + "order/form.gsp", VIEWS + "product/_row.gsp"));
        assertFalse(project.hasEdge(VIEWS + "order/form.gsp", VIEWS + "product/show.gsp"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"class UrlMappings {", "\u00e9"})
    void mappingsThatCannotBeParsedMayRenderAnything(String source) throws IOException {
        copyFixture();
        Path mappings;
        try (Stream<Path> walk = Files.walk(directory.resolve("grails-app/controllers"))) {
            mappings = walk.filter(path -> path.endsWith("UrlMappings.groovy")).findFirst().orElseThrow();
        }
        Files.write(mappings, source.getBytes(StandardCharsets.ISO_8859_1));
        CompiledProject project = new CompiledProject(directory).contribute();
        assertEquals(Set.of(directory.relativize(mappings).toString().replace('\\', '/')),
                project.unanalyzable.keySet());
        assertTrue(project.hasEdge("route:http:*:/**", VIEWS + "product/_row.gsp"));
        assertTrue(project.hasEdge(PACKAGE + "StatusApiSpec", "route:http:*:/**"));
    }

    @Test
    void aClassThatNamesThePageFileMayReadItsText() throws IOException {
        String receipt = VIEWS + "mail/_receipt.gsp";
        assertFalse(graph.edges.stream().anyMatch(edge -> edge.kind().equals("reads")));
        copyFixture();
        writeClassWithString("p/Direct", "grails-app/views/mail/_receipt.gsp");
        writeClassWithString("p/Indirect", "/mail/_receipt");
        writeClassWithString("p/Indirect$_closure1", ".gsp");
        writeClassWithString("p/Renderer", "/mail/receipt");
        CompiledProject project = new CompiledProject(directory).contribute();
        assertTrue(project.edges.contains(new Edge("class:p/Direct", receipt, "reads")));
        assertTrue(project.edges.contains(new Edge("class:p/Indirect", receipt, "reads")));
        assertTrue(project.edges.contains(new Edge("class:p/Renderer", receipt, "renders")));
        assertFalse(project.edges.contains(new Edge("class:p/Renderer", receipt, "reads")));
    }

    private void writeClassWithString(String name, String constant) throws IOException {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
        writer.visitField(Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "VALUE", "Ljava/lang/String;", null, constant);
        writer.visitEnd();
        Path file = directory.resolve("build/classes/java/main/" + name + ".class");
        Files.createDirectories(file.getParent());
        Files.write(file, writer.toByteArray());
    }

    @Test
    void aMalformedManifestCannotBeUsed() throws IOException {
        copyFixture();
        Files.writeString(directory.resolve("build/gsp-classes/main/gsp/views.properties"), "a=\\u00zz");
        CompiledProject project = new CompiledProject(directory).contribute();
        assertEquals(project.files, project.unanalyzable.keySet());
    }

    /**
     * The other project is in a directory of the application, as in a build whose root project has the gate, so the place
     * of its pages says nothing. One of them has the same name.
     */
    @Test
    void thePagesOfTheProjectWinOverThoseOfAProjectThatItDependsOn() throws IOException {
        Path root = directory.toRealPath();
        Path other = Files.createDirectories(root.resolve("app/library/build/gsp-classes/main/gsp"));
        Files.writeString(other.resolve("views.properties"), "/WEB-INF/grails-app/views/shared/_row.gsp=gsp_other_row_gsp\n"
                + "/WEB-INF/grails-app/views/only/there.gsp=gsp_other_there_gsp\n");
        SyntheticApp app = new SyntheticApp(root.resolve("app")).other(other.getParent())
                .page("shared/_row", "<li>row</li>").build();
        assertEquals(Set.of(), app.unanalyzable());
        assertTrue(app.graph().edges().contains(new Edge("class:gsp_shared__row_gsp",
                "file:grails-app/views/shared/_row.gsp", "gsp-class")), app.graph().edges().toString());
    }

    /** Also if a plugin has compiled the same text under the name, the page of the application was not compiled. */
    @Test
    void aCompiledPageOfAPluginIsNoneOfTheApplication() throws IOException {
        Path root = directory.toRealPath();
        for (boolean manifest : List.of(true, false)) {
            SyntheticApp app = new SyntheticApp(root.resolve("app" + manifest))
                    .pluginPage("one", "shared/_row", "<li>row</li>");
            Path page = root.resolve("app" + manifest + "/grails-app/views/shared/_row.gsp");
            Files.createDirectories(page.getParent());
            Files.writeString(page, "<li>row</li>");
            if (!manifest) {
                app.withoutManifest();
            }
            assertEquals(Map.of("grails-app/views/shared/_row.gsp", manifest ? "The page has no precompiled class"
                    : "No gsp/views.properties in the production class directories"),
                    app.build().graph().unanalyzableFiles());
        }
    }

    /**
     * A tag library names the template, and Grails takes the one of the application if there is one, so both are linked.
     * Of the two plugins with a page of this name, each one gets the class that was compiled from it.
     */
    @Test
    void pagesOfPluginsAreLinkedLikeThoseOfTheApplication() throws IOException {
        Path root = directory.toRealPath();
        SyntheticApp app = new SyntheticApp(root);
        for (String plugin : List.of("one", "two")) {
            app.pluginPage(plugin, "shared/_row", "<li>" + plugin + "</li><g:render template=\"/shared/cell\"/>");
        }
        app.pluginPage("one", "shared/_cell", "<b>cell</b>");
        app.page("shared/_row", "<li>row</li>").artefact("TagLib", "RowTagLib",
                "def row = { out << render(template: '/shared/row') }").build();
        assertEquals(Set.of(), app.unanalyzable());
        for (String project : List.of("", "one/", "two/")) {
            String file = "file:" + project + "grails-app/views/shared/_row.gsp";
            assertTrue(app.graph().edges().stream().anyMatch(edge -> edge.source().startsWith("class:app/RowTagLib")
                    && edge.target().equals(file) && edge.kind().equals("renders")), app.graph().edges().toString());
            List<String> classes = app.graph().edges().stream().filter(edge -> edge.target().equals(file)
                    && edge.kind().equals("gsp-class")).map(Edge::source).toList();
            assertEquals(List.of(project.isEmpty() ? "class:gsp_shared__row_gsp"
                    : "class:gsp_" + project.replace("/", "") + "_shared__row_gsp"), classes);
        }
        assertTrue(app.graph().edges().contains(new Edge("file:two/grails-app/views/shared/_row.gsp",
                "file:one/grails-app/views/shared/_cell.gsp", "renders")), app.graph().edges().toString());

        SyntheticApp stale = new SyntheticApp(root.resolve("stale")).pluginPage("one", "row", "<li>row</li>");
        Files.writeString(root.resolve("stale/one/grails-app/views/row.gsp"), "<li>changed</li>");
        assertEquals(Set.of("one/grails-app/views/row.gsp"), stale.build().unanalyzable());
    }

    @Test
    void servicesAreRegistered() {
        assertTrue(ServiceLoader.load(GraphContributor.class).stream()
                .anyMatch(provider -> provider.type() == GrailsGraphContributor.class));
        assertTrue(ServiceLoader.load(PolicyRuleContributor.class).stream()
                .anyMatch(provider -> provider.type() == GrailsPolicyRuleContributor.class));
    }

    private void copyFixture() throws IOException {
        for (String part : new String[] {"grails-app", "src", "build/classes", "build/gsp-classes"}) {
            try (Stream<Path> walk = Files.walk(FIXTURE.resolve(part))) {
                for (Path source : walk.toList()) {
                    Path target = directory.resolve(FIXTURE.relativize(source).toString());
                    if (Files.isDirectory(source)) {
                        Files.createDirectories(target);
                    } else {
                        Files.copy(source, target);
                    }
                }
            }
        }
    }
}
