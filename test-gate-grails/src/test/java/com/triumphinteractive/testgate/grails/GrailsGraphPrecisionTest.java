package com.triumphinteractive.testgate.grails;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.coverage.CoverageBaseline;
import com.triumphinteractive.testgate.core.selection.RecordedUse;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** One change must reach what can depend on it, and not every test of the application. */
class GrailsGraphPrecisionTest {

    private static final List<String> AREAS = List.of("Customer", "Order", "Product");
    private static final Set<String> ALL_PAGES = Set.of("CustomerPagesTest", "OrderPagesTest", "ProductPagesTest");

    @TempDir
    Path directory;

    /** A layout with navigation and scripts, and three areas that share helpers and look alike. */
    private SyntheticApp shop() throws IOException {
        SyntheticApp app = new SyntheticApp(directory);
        app.page("layouts/main", """
                <html><head><g:layoutHead/><script>
                  grid.render(data); function menu() { panel(1); }
                  loader.include(module);
                </script></head><body>
                <!-- include the navigation, page: all -->
                <g:link controller="customer">C</g:link> <g:link controller="order" action="index">O</g:link>
                <a href="${createLink(controller: 'product', action: 'edit')}">P</a>
                <nav:menu/><g:layoutBody/><g:render template="/shared/footer"/></body></html>
                """);
        app.page("shared/_footer", "<footer/>");
        app.page("shared/_entries", "<ul/>");
        app.artefact("TagLib", "MenuTagLib", """
                static namespace = 'nav'
                def menu = { attrs ->
                    out << link(action: 'index') << link(action: 'edit') << link(uri: '//cdn')
                    out << 'a' + '//' + './' + '../'
                    out << render(template: '/shared/entries')
                }
                """);
        app.artefact("Interceptor", "AccessInterceptor", """
                boolean before() {
                    if (actionName in ['index', 'edit', 'form']) { redirect(uri: '/product') }
                    true
                }
                """);
        app.artefact("Service", "LinkService", """
                String home() { '//' }
                List<String> all() { ['/customer', '/order', '/product', '/product/index/', 'index', 'edit'] }
                """);
        for (String area : AREAS) {
            String name = area.toLowerCase();
            app.type(area, "String name");
            app.artefact("Service", area + "Service", "def find(id) { new " + area + "(name: id) }");
            app.artefact("Controller", area + "Controller", "def " + name + "Service\ndef linkService\n"
                    + "def index() { [all: " + name + "Service.find(1), home: linkService.home()] }\n"
                    + "def edit() { [one: " + name + "Service.find(params.id)] }");
            app.page(name + "/index", "<g:each in=\"${all}\"><g:render template=\"row\"/></g:each>", area);
            app.page(name + "/edit", "<g:render template=\"form\"/>", area);
            app.page(name + "/_row", "<td>${it.name}</td>", area);
            app.page(name + "/_form", "<f:field bean=\"one\" property=\"name\"/>", area);
            app.page(name + "/name/_field", "<input name=\"${property}\"/>");
            app.test(area + "ServiceTest", "assert new " + area + "Service().find(1)");
            app.test(area + "PagesTest", "assert open('/" + name + "/index') && open('/" + name + "/edit')");
        }
        app.artefact("UrlMappings", "UrlMappings", "static mappings = {\n\"/$controller/$action?/$id?\" {}\n}");
        return app.build();
    }

    @Test
    void aChangeOfOneAreaReachesOnlyItsOwnTests() throws IOException {
        SyntheticApp app = shop();
        assertEquals(Set.of(), app.unanalyzable());
        for (String area : AREAS) {
            String name = area.toLowerCase();
            Set<String> pages = Set.of(area + "PagesTest");
            Set<String> all = Set.of(area + "PagesTest", area + "ServiceTest");
            assertEquals(all, app.testsOfClass(area));
            assertEquals(all, app.testsOfClass(area + "Service"));
            assertEquals(pages, app.testsOfClass(area + "Controller"));
            for (String view : List.of("/index", "/edit", "/_row", "/_form", "/name/_field")) {
                assertEquals(pages, app.testsOfPage(name + view), name + view);
            }
        }
    }

    @Test
    void whatAllPagesShareReachesAllTheirTests() throws IOException {
        SyntheticApp app = shop();
        assertEquals(ALL_PAGES, app.testsOfPage("layouts/main"));
        assertEquals(ALL_PAGES, app.testsOfPage("shared/_footer"));
        assertEquals(ALL_PAGES, app.testsOfPage("shared/_entries"));
        assertEquals(ALL_PAGES, app.testsOfClass("MenuTagLib"));
        assertEquals(ALL_PAGES, app.testsOfClass("LinkService"));
    }

    @Test
    void aConstantWithoutANameSaysNothingAboutAPage() throws IOException {
        SyntheticApp app = new SyntheticApp(directory).page("order/show", "x").page("order/_row", "x")
                .type("Separators", "def all() { ['/', '//', './', '../', '../..', '. /', ' ', 'view'] }")
                .artefact("Controller", "OrderController", "def show() { redirect(uri: '//') }")
                .artefact("Controller", "HomeController", "def index() { redirect(uri: '../') }")
                .type("Reader", "def text(name) { new File('grails-app/views/', name + '.gsp').text }")
                .type("Walker", "def files() { new File('grails-app/views').listFiles() }")
                .build();
        assertEquals(Set.of(), app.pagesOfClass("Separators"));
        assertEquals(Set.of(), app.pagesOf("route:controller-views/home", "renders"));
        // Any class can get a path from another one, so nothing shows that such a class reads no page.
        for (String reader : List.of("Reader", "Walker")) {
            assertEquals(Set.of("order/show", "order/_row"), app.pagesOf("class:app/" + reader, "reads"));
        }
    }

    @Test
    void anAddressIsNoStartOfAPageName() throws IOException {
        SyntheticApp app = new SyntheticApp(directory)
                .page("contact/form", "x").page("contact/_card", "x").page("contactUs", "x")
                .type("Addresses", "def all() { ['/contact', \"${this}\", \"a ${this} b\"] }")
                .type("Exact", "def all() { '/contact/form' }")
                .type("Start", "def one(name) { \"/contact${name}\" }")
                .type("Directory", "static final String CONTACT = '/contact/'")
                .type("Mailer", "def send(name) { mail { body(view: '/contact' + name) } }")
                .type("Typed", "def send(name) { new org.springframework.web.servlet.ModelAndView('/contact' + name) }")
                .type("Reader", "def text(name) { load('/contact' + name + '.gsp') }")
                .test("RenderingTest", "render(template: '/contact' + kind)")
                .library("package org.springframework.web.servlet\nclass ModelAndView {\n"
                        + "ModelAndView(String view) {}\n}\n")
                .build();
        Set<String> all = Set.of("contact/form", "contact/_card", "contactUs");
        assertEquals(Set.of(), app.pagesOfClass("Addresses"));
        assertEquals(Set.of("contact/form"), app.pagesOfClass("Exact"));
        assertEquals(all, app.pagesOfClass("Start"));
        assertEquals(Set.of("contact/form", "contact/_card"), app.pagesOfClass("Directory"));
        assertEquals(all, app.pagesOfClass("Mailer"));
        assertEquals(all, app.pagesOfClass("Typed"));
        assertEquals(all, app.pagesOf("class:app/Reader", "reads"));
        assertEquals(all, app.pagesOfClass("RenderingTest"));
    }

    /** A route says which pages a controller renders. That it reads the text of one of them is an edge of the class. */
    @Test
    void aControllerReadsOnlyThePagesOfWhichItNamesTheSource() throws IOException {
        SyntheticApp app = new SyntheticApp(directory)
                .page("mail/receipt", "x").page("mail/_line", "x").page("mail/other", "x").page("index", "x")
                .page("receipt/index", "x").page("receipt/show", "x").page("folder/show", "x")
                .artefact("Controller", "ReceiptController", """
                        def index() { [address: '/mail/other', kind: 'show'] }
                        def show() { render(view: 'show') }
                        def raw() { render(text: new File('grails-app/views/mail/receipt.gsp').text) }
                        """)
                .artefact("Controller", "ClosureController", """
                        def raw() { ['mail/_line.gsp'].collect { new File('grails-app/views/mail/_line.gsp').text } }
                        """)
                .artefact("Controller", "PartsController", "def raw() { text('/mail/' + params.kind + '.gsp') }")
                .artefact("Controller", "FolderController", "def raw() { new File('grails-app/views/mail').list() }")
                .artefact("Controller", "DotController", "def raw() { new File('./grails-app/views/mail/_line.gsp').text }")
                .artefact("Controller", "ModuleController",
                        "def raw() { new File('web/grails-app/views/mail/_line.gsp').text }")
                .artefact("Controller", "PlainController", "def index() { render(view: '/mail/receipt') }")
                .artefact("UrlMappings", "UrlMappings", """
                        static mappings = {
                            "/"(view: '/index')
                            "/raw" { text = new File('grails-app/views/mail/other.gsp').text }
                        }
                        """)
                .test("RawTest", "assert open('raw')").test("MailTest", "assert open('mail')")
                .build();
        assertEquals(Set.of("mail/receipt"), app.pagesOf("class:app/ReceiptController", "reads"));
        for (String controller : List.of("ClosureController", "DotController", "ModuleController")) {
            assertEquals(Set.of("mail/_line"), app.pagesOf("class:app/" + controller, "reads"), controller);
        }
        Set<String> mail = Set.of("mail/receipt", "mail/_line", "mail/other");
        assertEquals(mail, app.pagesOf("class:app/PartsController", "reads"));
        assertEquals(mail, app.pagesOf("class:app/FolderController", "reads"));
        assertEquals(Set.of(), app.pagesOf("class:app/PlainController", "reads"));
        assertEquals(Set.of("mail/other"), app.pagesOf("class:app/UrlMappings", "reads"));
        // What a controller renders still belongs to its route.
        assertEquals(Set.of(), app.pagesOfClass("ReceiptController"));
        assertTrue(app.pagesOf("route:controller-views/receipt", "renders")
                .containsAll(Set.of("receipt/index", "receipt/show", "mail/receipt", "mail/other")));
        assertEquals(Set.of("mail/receipt"), app.pagesOf("route:controller-views/plain", "renders"));

        // The recording decides about the page, and the test that read its text is one of those that it names.
        TreeMap<String, SortedSet<String>> ran = new TreeMap<>(Map.of(
                "app.RawTest", new TreeSet<>(Set.of("app/RawTest", "app/ReceiptController", "app/PartsController",
                        "app/FolderController")),
                "app.MailTest", new TreeSet<>(Set.of("app/MailTest", "gsp_mail_receipt_gsp", "gsp_receipt_show_gsp"))));
        RecordedUse recording = new RecordedUse(new CoverageBaseline("b", new TreeMap<>(), new TreeMap<>(),
                new TreeSet<>(), ran, new TreeSet<>(), new TreeMap<>(), new TreeMap<>()),
                List.of(app.graph(), app.graph()));
        String receipt = "file:grails-app/views/mail/receipt.gsp";
        assertEquals("gsp_mail_receipt_gsp", recording.pageOf(receipt));
        assertEquals("app.FolderController", recording.readerThatRan("app.RawTest", receipt));
        assertNull(recording.readerThatRan("app.MailTest", receipt));
        String show = "file:grails-app/views/receipt/show.gsp";
        assertEquals("gsp_receipt_show_gsp", recording.pageOf(show));
        assertNull(recording.readerThatRan("app.RawTest", show));
    }

    /** An exact name does not hide the other pages that a continued constant can mean. */
    @Test
    void aContinuedConstantMeansThePageOfThatNameAndLongerOnes() throws IOException {
        SyntheticApp app = new SyntheticApp(directory)
                .page("mail", "x").page("mail/receipt", "x").page("mail/receiptPdf", "x").page("mail/_receiptLine", "x")
                .java("JavaReader",
                        "String path(String v) { return \"grails-app/views/mail/receipt\" + v + \".gsp\"; }")
                .java("JavaFormat", "String path(String v) { return "
                        + "String.format(\"grails-app/views/mail/receipt%s.gsp\", v); }")
                .java("JavaFolder", "java.io.File file(String v) { "
                        + "return new java.io.File(\"grails-app/views/mail\", v + \".gsp\"); }")
                .type("GroovyReader", "def path(v) { \"grails-app/views/mail/receipt${v}.gsp\" }")
                .type("PlusReader", "def path(v) { 'grails-app/views/mail/receipt' + v + '.gsp' }")
                .type("ValueReader", "static P = 'grails-app/views/mail/receipt'\ndef path(v) { \"${P}${v}.gsp\" }")
                .type("Renderer", "def send(v) { render(template: \"/mail/receipt$v\") }")
                .type("PlusRenderer", "def send(v) { render(view: '/mail/receipt' + v) }")
                .artefact("Controller", "HomeController", "def index() { render(view: '/mail/receipt' + params.v) }")
                .type("Exact", "def send() { render(view: '/mail/receipt') }")
                .build();
        Set<String> receipts = Set.of("mail/receipt", "mail/receiptPdf", "mail/_receiptLine");
        for (String reader : List.of("JavaReader", "JavaFormat", "GroovyReader", "PlusReader", "ValueReader")) {
            assertEquals(receipts, app.pagesOf("class:app/" + reader, "reads"), reader);
        }
        assertTrue(app.pagesOf("class:app/JavaFolder", "reads").containsAll(receipts));
        assertEquals(receipts, app.pagesOfClass("Renderer"));
        assertEquals(receipts, app.pagesOfClass("PlusRenderer"));
        assertEquals(receipts, app.pagesOf("route:controller-views/home", "renders"));
        assertEquals(Set.of("mail/receipt"), app.pagesOfClass("Exact"));
    }

    /** The service that looks a page up does not name it, and the helper that names it does not render. */
    @Test
    void anAddedPageReachesTheTestOfALookupThroughAHelper() throws IOException {
        Map<String, String> helpers = new TreeMap<>(Map.of(
                "Plus", "static String page(v) { '/mail/rec' + v }",
                "StaticPlus", "@groovy.transform.CompileStatic\nstatic String page(v) { '/mail/rec' + v }",
                "Concat", "static String page(v) { '/mail/rec'.concat(v) }",
                "Shift", "static String page(v) { ('/mail/rec' << v).toString() }",
                "Builder", "static String page(v) { new StringBuilder('/mail/rec').append(v).toString() }",
                "Format", "static String page(v) { String.format('/mail/rec%s', v) }",
                "Join", "static String page(v) { ['/mail/rec', v].join('') }",
                "Field", "static final String START = '/mail/rec'\nstatic String page(v) { START + v }",
                "Value", "static String page(v) { def start = '/mail/rec'; \"$start$v\" }"));
        helpers.put("Closure", "static page = { v -> def start = '/mail/rec'; [v].collect { start + it }[0] }");
        SyntheticApp app = new SyntheticApp(directory).page("mail/receipt", "x").page("mail/other", "x");
        for (Map.Entry<String, String> helper : helpers.entrySet()) {
            String name = helper.getKey();
            app.type(name + "Pages", helper.getValue());
            app.type(name + "Mailer", "def pages\ndef send(v) { pages.find(" + name + "Pages.page(v)) }");
            app.test(name + "MailerTest", "assert !new " + name + "Mailer().send('eipt')");
        }
        app.type("Addresses", "def all(url) { url == '/mail/rec' || ['/mail/rec', \"${url}\", \"a ${url} b\"] }");
        app.build();
        for (String name : helpers.keySet()) {
            assertTrue(app.testsOfPage("mail/receipt").contains(name + "MailerTest"), name);
            assertFalse(app.testsOfPage("mail/other").contains(name + "MailerTest"), name);
        }
        assertEquals(Set.of("mail/receipt"), app.pagesOf("class:app/PlusPages", "may-render"));
        assertEquals(Set.of(), app.pagesOf("class:app/Addresses", "may-render"));
        assertEquals(Set.of(), app.pagesOfClass("Addresses"));
    }

    /** Which directory a relative name means depends on the request, not on the page. */
    @Test
    void aPageThatIsRenderedInAnyRequestDoesNotJoinTheControllers() throws IOException {
        SyntheticApp app = new SyntheticApp(directory)
                .page("shared/_panel", "<g:render template=\"row\"/>")
                .page("order/show", "<g:render template=\"/shared/panel\"/>").page("order/_row", "x")
                .page("product/show", "<p:cell/>").page("product/_row", "x")
                .artefact("Controller", "OrderController", "def show() {}")
                .artefact("Controller", "ProductController", "def show() {}")
                .artefact("TagLib", "PanelTagLib", """
                        static namespace = 'p'
                        def panel = { attrs -> out << render(template: '/shared/panel') }
                        """)
                .artefact("TagLib", "CellTagLib", """
                        static namespace = 'p'
                        def cell = { attrs -> out << tmpl.row() }
                        """)
                .build();
        Set<String> rows = Set.of("order/_row", "product/_row");
        assertEquals(Set.of(), app.pagesOfPage("shared/_panel"));
        assertTrue(app.pagesOfClass("PanelTagLib").containsAll(rows));
        assertTrue(app.pagesOfClass("CellTagLib").containsAll(rows));
        assertTrue(app.pagesOfPage("order/show").contains("order/_row"));
        assertFalse(app.pagesOfPage("order/show").contains("product/_row"));
        assertTrue(app.pagesOf("route:controller-views/order", "renders").contains("order/_row"));
        assertFalse(app.pagesOf("route:controller-views/order", "renders").contains("product/_row"));
    }

    @Test
    void anInterceptorRendersRelativeToTheController() throws IOException {
        SyntheticApp app = new SyntheticApp(directory).page("order/denied", "x").page("product/denied", "x")
                .artefact("Interceptor", "RenderingInterceptor", "boolean before() { render(view: 'denied'); false }")
                .artefact("Interceptor", "PropertyInterceptor", """
                        private String shown
                        void setView(String name) { shown = name }
                        boolean after() { view = 'denied'; true }
                        """)
                .artefact("Interceptor", "StaticInterceptor", """
                        private String shown
                        void setView(String name) { shown = name }
                        @groovy.transform.CompileStatic
                        boolean after() { setView('denied'); true }
                        """)
                .artefact("Interceptor", "OtherInterceptor", "boolean before() { log('denied'); true }")
                .build();
        Set<String> both = Set.of("order/denied", "product/denied");
        assertEquals(both, app.pagesOfClass("RenderingInterceptor"));
        assertEquals(both, app.pagesOfClass("PropertyInterceptor"));
        assertEquals(both, app.pagesOfClass("StaticInterceptor"));
        assertEquals(Set.of(), app.pagesOfClass("OtherInterceptor"));
    }

    @Test
    void fieldTemplatesBelongToTheControllerOrToAllOfThem() throws IOException {
        SyntheticApp app = new SyntheticApp(directory)
                .page("order/edit", "<f:all bean=\"order\"/>")
                .page("shared/_form", "<f:field bean=\"b\" property=\"p\"/>")
                .page("order/name/_field", "x").page("admin/order/edit/name/_widget", "x")
                .page("product/name/_field", "x")
                .page("_fields/string/_field", "x").page("templates/_fields/_list", "x").page("_plain", "x")
                .artefact("Controller", "OrderController", "def edit() {}")
                .artefact("Controller", "ProductController", "def edit() { render(template: '/shared/form') }")
                .build();
        assertEquals(Set.of("order/name/_field", "admin/order/edit/name/_widget", "_fields/string/_field",
                "templates/_fields/_list"), app.pagesOfPage("order/edit"));
        assertEquals(Set.of("_fields/string/_field", "templates/_fields/_list"), app.pagesOfPage("shared/_form"));
        assertTrue(app.pagesOf("route:controller-views/product", "renders").contains("product/name/_field"));
    }

    @Test
    void aMethodCallIsNoLookupOfABean() throws IOException {
        SyntheticApp app = new SyntheticApp(directory)
                .artefact("Service", "Settings", "def all() { 1 }")
                .type("Caller", "static mapping = { settings(column: 'x') }")
                .type("Lookup", "def one(ctx) { ctx.getBean('settings') }")
                .type("Property", "def one(ctx) { ctx.settings }")
                .type("Subscript", "def one(ctx) { ctx['settings'] }")
                .type("Injected", "def settings")
                .type("Both", "def one(ctx) { ctx.settings; settings() }")
                .build();
        for (String user : List.of("Lookup", "Property", "Subscript", "Injected", "Both")) {
            assertTrue(app.hasEdge(user, "Settings", "bean-name"), user);
        }
        assertFalse(app.hasEdge("Caller$__clinit__closure1", "Settings", "bean-name"));
    }
}
