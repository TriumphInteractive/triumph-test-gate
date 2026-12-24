package com.triumphinteractive.testgate.spring.graph;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ServiceLoader;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.triumphinteractive.testgate.core.graph.GraphContributor;

import static com.triumphinteractive.testgate.spring.graph.SampleProject.path;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpringBootGraphContributorTest {

    private static final String VIEWS = "route:controller-views/app.OrderController";

    @TempDir
    Path root;

    private SampleProject project;

    @BeforeEach
    void createProject() {
        project = new SampleProject(root);
    }

    private SampleProject controller(String body) {
        return project.java("app.OrderController", "@Controller public class OrderController {" + body + "}");
    }

    private Set<String> views(String kind) {
        return project.targets(VIEWS, kind);
    }

    @Test
    void isFoundAsAService() {
        assertTrue(ServiceLoader.load(GraphContributor.class).stream()
                .anyMatch(provider -> provider.type() == SpringBootGraphContributor.class));
    }

    @Test
    void combinesClassAndMethodMappings() throws IOException {
        project.java("app.Api", """
                @RestController @RequestMapping({"/api", "v2/"})
                public class Api {
                    @GetMapping String all() { return ""; }
                    @RequestMapping(path = {"/a", "b/{id}"}, method = {RequestMethod.PUT, RequestMethod.POST})
                    String some() { return ""; }
                    @RequestMapping("/any") String any() { return ""; }
                }
                """).analyze();

        Set<String> controller = Set.of("class:app/Api");
        for (String route : Set.of("GET:/api", "GET:/v2", "PUT:/api/a", "POST:/api/a", "PUT:/api/b/{id}",
                "POST:/v2/b/{id}", "*:/api/any", "*:/v2/any")) {
            assertEquals(controller, project.targets("route:http:" + route, "route"), route);
        }
    }

    @Test
    void understandsComposedAnnotationsAndInheritedMappings() throws IOException {
        project.java("app.AdminGet", """
                import java.lang.annotation.*;
                import org.springframework.core.annotation.AliasFor;
                @Retention(RetentionPolicy.RUNTIME) @RequestMapping(method = RequestMethod.GET)
                public @interface AdminGet {
                    @AliasFor(annotation = RequestMapping.class, attribute = "path") String[] at() default {};
                }
                """).java("app.Page", """
                import java.lang.annotation.*;
                @Retention(RetentionPolicy.RUNTIME) @Controller @RequestMapping("/admin") public @interface Page { }
                """).java("app.Contract", "public interface Contract { @DeleteMapping(\"/{id}\") String remove(); }")
                .java("app.Admin", """
                        @Page public class Admin implements Contract {
                            @AdminGet(at = "/home") public String home() { return "admin/home"; }
                            public String remove() { return "redirect:/admin/home"; }
                        }
                        """).template("admin/home.html", "").analyze();

        assertEquals(Set.of("class:app/Admin"), project.targets("route:http:GET:/admin/home", "route"));
        assertEquals(Set.of("class:app/Admin"), project.targets("route:http:DELETE:/admin/{id}", "route"));
        assertEquals(Set.of("admin/home.html"), project.targets("route:controller-views/app.Admin", "view"));
    }

    @Test
    void readsLiteralFunctionalRoutes() throws IOException {
        project.java("app.Functional", """
                import org.springframework.web.servlet.function.*;
                public class Functional {
                    RouterFunction<ServerResponse> routes() {
                        return RouterFunctions.route().GET("/ping", request -> ServerResponse.ok().build())
                                .POST("/ping", request -> ServerResponse.ok().build()).build();
                    }
                }
                """).analyze();

        assertEquals(Set.of("class:app/Functional"), project.targets("route:http:GET:/ping", "route"));
        assertEquals(Set.of("class:app/Functional"), project.targets("route:http:POST:/ping", "route"));
    }

    @Test
    void linksControllerViewsThroughTheVirtualRouteOnly() throws IOException {
        controller("""
                @GetMapping("/a") String list(boolean compact) {
                    return compact ? "orders/compact" : "orders/list :: rows"; }
                @GetMapping("/b") ModelAndView show() { return new ModelAndView("/orders/show"); }
                @PostMapping("/c") String save(String id) { return "redirect:/orders/" + id; }
                @GetMapping("/d") String none() { return "forward:/orders/other"; }
                """);
        for (String name : Set.of("compact", "list", "show", "other")) {
            project.template("orders/" + name + ".html", "<p/>");
        }
        project.analyze();

        assertEquals(Set.of("orders/compact.html", "orders/list.html", "orders/show.html"), views("view"));
        assertEquals(Set.of(), views("view-dynamic"));
        assertEquals(Set.of("class:app/OrderController"), views("route-owner"));
        assertTrue(project.edges.stream().noneMatch(edge -> edge.source().startsWith("class:")
                && edge.target().startsWith("file:")));
        assertEquals(Set.of(path("orders/compact.html"), path("orders/list.html"), path("orders/show.html")),
                project.files);
        assertEquals(Set.of(path("orders/other.html")), project.unknownUsers.keySet());
    }

    @Test
    void linksOtherClassesDirectly() throws IOException {
        project.java("org.thymeleaf.TemplateEngine",
                        "public class TemplateEngine { public String process(String name, Object context) { return name; } }")
                .java("app.Warmer", """
                        @Component public class Warmer {
                            void warm() { new org.thymeleaf.TemplateEngine().process("shell", null); }
                        }
                        """)
                .testJava("app.ShellTest", "class ShellTest { String expected = \"shell\"; }")
                .template("shell.html", "").analyze();

        assertEquals(Set.of("shell.html"), project.targets("class:app/Warmer", "view"));
        assertEquals(Set.of("shell.html"), project.targets("class:app/ShellTest", "view"));
        assertEquals(Set.of(path("shell.html")), project.files);
    }

    @Test
    void punctuationIsNoComputedName() throws IOException {
        project.java("app.Joiner", "class Joiner { String separator = \", \"; String j(String a) { return a + \"$\"; } }")
                .template("shell.html", "").analyze();

        assertEquals(Set.of(), project.targets("class:app/Joiner", "view-dynamic"));
    }

    @Test
    void aTestAloneDoesNotExplainWhoRendersAProductionTemplate() throws IOException {
        project.testJava("app.MailTest", "class MailTest { String name = \"mail\"; }").template("mail.html", "")
                .testResource("templates/stub.html", "")
                .testJava("app.StubTest", "class StubTest { String name = \"stub\"; }").analyze();

        assertEquals(Set.of(path("mail.html")), project.unknownUsers.keySet());
        assertEquals(Set.of("src/test/resources/templates/stub.html"), project.files);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "String view(String name) { return name; }",
            "String view(String name) { return name.trim(); }",
            "String view(String name) { String v = \"a\"; for (char c : name.toCharArray()) { v = name; } return v; }",
            "String view(String name) { String v = \"a\"; try { v = name; name.trim(); v = \"a\"; }"
                    + " catch (RuntimeException e) { return v; } return v; }",
            "String view(String name) { return pick(name); } private String pick(String n) { return n; }",
            "String view(String name) { if (name.isEmpty()) { name = \"a\"; } return name; }",
            "ModelAndView view(String name) { long skip = 1L; return new ModelAndView(name, \"a\", skip); }"})
    void aControllerThatComputesTheNameDependsOnAllTemplates(String method) throws IOException {
        controller("@GetMapping(\"/x\") " + method).template("a.html", "").template("b.html", "").analyze();

        Set<String> all = views("view-dynamic");
        all.addAll(views("view"));
        assertEquals(Set.of("a.html", "b.html"), all);
        assertTrue(project.unknownUsers.containsKey(path("b.html")), "nothing names b");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "String view(int i) { return switch (i) { case 1 -> \"a\"; case 2 -> pick(); default -> null; }; }"
                    + " private String pick() { return \"b\"; }",
            "String view(int i) { String v; try { v = i > 1 ? \"a\" : \"b\"; } finally { i++; } return v; }",
            "String view(int i) { long n = 2L * i; String v = \"a\"; while (n-- > 0) { v = \"b\"; } return v; }"})
    void aControllerWithConstantNamesHasNoDynamicEdges(String method) throws IOException {
        controller("@GetMapping(\"/x\") " + method).template("a.html", "").template("b.html", "")
                .template("c.html", "").analyze();

        assertEquals(Set.of("a.html", "b.html"), views("view"));
        assertEquals(Set.of(), views("view-dynamic"));
    }

    @Test
    void aPartlyKnownNameMatchesAsAPattern() throws IOException {
        controller("@GetMapping(\"/x\") String view(String tab) { return \"tabs/\" + tab + \"/main\"; }")
                .template("tabs/one/main.html", "").template("tabs/two/main.html", "").template("tabs/one/side.html", "")
                .analyze();

        assertEquals(Set.of("tabs/one/main.html", "tabs/two/main.html"), views("view"));
        assertEquals(Set.of(path("tabs/one/side.html")), project.unknownUsers.keySet());
    }

    /** The computed part may be {@code ..}. A constant that nobody looks up is only a guess and stays narrow. */
    @Test
    void aControllerThatComputesAPartOfTheNameDependsOnAllTemplates() throws IOException {
        project.java("app.Tabs", "@Controller class Tabs { @GetMapping(\"/\") String tab(String tab) {"
                        + " return \"tabs/\" + tab + \"/main\"; } }")
                .java("app.Links", "class Links { String link(String tab) { return \"tabs/\" + tab + \"/main\"; } }")
                .template("tabs/first/main.html", "").template("main.html", "").analyze();
        assertEquals(Set.of("tabs/first/main.html"), project.targets("route:controller-views/app.Tabs", "view"));
        assertEquals(Set.of("main.html"), project.targets("route:controller-views/app.Tabs", "view-dynamic"));
        assertEquals(Set.of("tabs/first/main.html"), project.targets("class:app/Links", "view"));
        assertEquals(Set.of(), project.targets("class:app/Links", "view-dynamic"));
    }

    /** The recorder knows whether that method ran at boot, so creating the class at boot does not matter. */
    @Test
    void aComputedLookupOutsideOfAControllerBelongsToItsMethod() throws IOException {
        project.java("org.thymeleaf.TemplateEngine",
                        "public class TemplateEngine { public String process(String name, Object context) { return name; } }")
                .java("app.Mail", "class Mail { void send(String kind) { "
                        + "new org.thymeleaf.TemplateEngine().process(\"mail/\" + kind, null); } void check() { } }")
                .template("mail/a.html", "").template("b.html", "").analyze();
        assertEquals(Set.of("mail/a.html"), project.targets("class:app/Mail", "view"));
        assertEquals(Set.of("b.html"),
                project.targets("class:app/Mail", "view-dynamic@send(Ljava/lang/String;)V"));
        assertEquals(2, project.edges.stream().filter(edge -> edge.source().equals("class:app/Mail")).count());
    }

    @Test
    void derivesTheDefaultViewNameFromThePath() throws IOException {
        controller("""
                @GetMapping("/orders/list") void list(Model model) { }
                @GetMapping("/orders/{tab}/tab") String tab() { return null; }
                @GetMapping("/orders/json") @ResponseBody java.util.Map<String, String> json() { return null; }
                """).template("orders/list.html", "").template("orders/one/tab.html", "").template("orders/json.html", "")
                .analyze();

        assertEquals(Set.of("orders/list.html", "orders/one/tab.html"), views("view"));
    }

    @Test
    void controllersThatRenderDuringStartupHaveNoDirectEdgeEither() throws IOException {
        controller("""
                public void run() { warm("shell"); }
                void warm(String name) { }
                @GetMapping("/") String home() { return "home"; }
                """).template("shell.html", "").template("home.html", "").analyze();

        assertEquals(Set.of("home.html", "shell.html"), views("view"));
        assertEquals(Set.of(), project.targets("class:app/OrderController", "view"));
    }

    @Test
    void declaresTemplatesThatSpringBootFindsByConvention() throws IOException {
        controller("@GetMapping(\"/x\") String x(Model m) { m.addAttribute(\"error\", 1); return \"index\"; }")
                .template("error.html", "<div th:replace=\"~{parts/nav :: nav}\"></div>").template("error/404.html", "")
                .template("index.html", "<div th:replace=\"~{parts/body :: b}\"></div>")
                .template("parts/nav.html", "").template("parts/body.html", "").analyze();

        assertEquals(Set.of(path("error.html"), path("error/404.html"), path("index.html"), path("parts/nav.html"),
                path("parts/body.html")), project.unknownUsers.keySet());
    }

    @Test
    void anExplicitRootRouteReplacesTheWelcomePage() throws IOException {
        controller("@GetMapping(\"/\") String x() { return \"index\"; }").template("index.html", "").analyze();

        assertEquals(Set.of(path("index.html")), project.files);
    }

    @Test
    void thymeleafIncludesAndDynamicReferences() throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"page\"; }"
                + "@GetMapping(\"/y\") String y() { return \"plain\"; }")
                .template("page.html", "<div th:replace=\"${panel}\"></div>")
                .template("plain.html", "<div th:insert=\"~{parts/row :: row(1)}\"></div>")
                .template("parts/row.html", "").template("parts/unused.html", "").analyze();

        assertEquals(Set.of("plain.html", "parts/row.html", "parts/unused.html"),
                project.targets("file:" + path("page.html"), "template-dynamic"));
        assertEquals(Set.of("parts/row.html"), project.targets("file:" + path("plain.html"), "template"));
        assertEquals(Set.of(path("page.html"), path("plain.html"), path("parts/row.html")), project.files);
        assertEquals(Set.of(path("parts/unused.html")), project.unknownUsers.keySet());
    }

    @Test
    void followsConfiguredLocations() throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"page\"; }")
                .resource("application.yml", """
                        spring:
                          thymeleaf:
                            cache: false
                            prefix: "classpath:/views/" # moved
                            suffix: .xhtml
                        """)
                .resource("views/page.xhtml", "").template("page.html", "").analyze();

        assertEquals(Set.of("src/main/resources/views/page.xhtml"), project.files);
        assertEquals(Set.of("file:src/main/resources/views/page.xhtml"), views("view"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"spring.thymeleaf.prefix=${views}", "spring.thymeleaf.prefix=file:/srv/views/",
            "spring.thymeleaf.prefix[0]=classpath:/${x}/"})
    void givesUpOnLocationsThatItCannotResolve(String property) throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"page\"; }").resource("application.properties", property)
                .template("page.html", "").analyze();

        assertEquals(Set.of(path("page.html")), project.unanalyzable.keySet());
        assertEquals(Set.of(), project.files);
    }

    @Test
    void givesUpWhenATestOrAClassChangesTheTemplateLookup() throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"page\"; }").template("page.html", "")
                .testJava("app.Props", "class Props { String p = \"spring.thymeleaf.prefix=classpath:/other/\"; }")
                .analyze();
        assertEquals(Set.of(path("page.html")), project.unanalyzable.keySet());

        SampleProject custom = new SampleProject(root.resolve("custom"));
        custom.java("org.thymeleaf.templateresolver.ClassLoaderTemplateResolver",
                        "public class ClassLoaderTemplateResolver { }")
                .java("app.Mail", "class Mail { String view = \"page\"; Object resolver = "
                        + "new org.thymeleaf.templateresolver.ClassLoaderTemplateResolver(); }")
                .template("page.html", "").analyze();
        assertEquals(Set.of(path("page.html")), custom.unanalyzable.keySet());
    }

    @Test
    void anUnreadableTemplateIsUnanalyzableAndMayIncludeAnything() throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"page\"; }"
                + "@GetMapping(\"/y\") String y() { return \"other\"; }")
                .template("page.html", "").template("other.html", "");
        Files.write(root.resolve(path("page.html")), "\u00e9".getBytes(StandardCharsets.ISO_8859_1));
        project.analyze();

        assertEquals(Set.of(path("page.html")), project.unanalyzable.keySet());
        assertEquals(Set.of("other.html"), project.targets("file:" + path("page.html"), "template-dynamic"));
    }

    @Test
    void aFragmentParameterDoesNotHideAModelVariable() throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"screen\"; }")
                .java("app.Other", "@Controller class Other { @GetMapping(\"/y\") String y() { return \"slot\"; } }")
                .template("screen.html", "<p th:fragment=\"unused(part)\">text</p><div th:replace=\"~{${part}}\"></div>")
                .template("slot.html", "").analyze();

        assertEquals(Set.of("slot.html"), project.targets("file:" + path("screen.html"), "template-dynamic"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"~{layout}", "~{layout :: main}", "~{./layout.html :: page}", "~{'lay' + ${x} :: page}"})
    void aLayoutThatIsUsedWithoutParametersMayIncludeAnything(String use) throws IOException {
        layoutUsedBy("page.html", "<a th:replace=\"" + use + "\"></a>").analyze();

        assertEquals(Set.of("page.html", "slot.html"), layoutIncludes());
    }

    @Test
    void aLayoutThatIsAViewItselfMayIncludeAnything() throws IOException {
        layoutUsedBy("page.html", "").java("app.Other",
                "@Controller class Other { @GetMapping(\"/y\") String y() { return \"layout\"; } }").analyze();

        assertEquals(Set.of("page.html", "slot.html"), layoutIncludes());
    }

    @Test
    void aLayoutThatAlwaysGetsItsContentHasNoIncludesOfItsOwn() throws IOException {
        layoutUsedBy("page.html", "<a th:replace=\"~{layout :: page('T', ~{:: main})}\"><main></main></a>").analyze();

        assertEquals(Set.of(), layoutIncludes());
    }

    private SampleProject layoutUsedBy(String name, String content) {
        return controller("@GetMapping(\"/x\") String x() { return \"page\"; }")
                .template("layout.html", "<html th:fragment=\"page(title, content)\"><main><div th:replace=\"${content}\">"
                        + "</div></main></html>")
                .template("slot.html", "").template(name, content);
    }

    private Set<String> layoutIncludes() {
        return project.targets("file:" + path("layout.html"), "template-dynamic");
    }

    @ParameterizedTest
    @ValueSource(strings = {"~{|parts/${name}|}", "|parts/${name}|", "~{|parts/${name}| :: x}", "~{'parts/' + ${name}}",
            "~{parts/__${name}__}", "${x} ? ~{|parts/${name}|} : ~{}", "~{${name} + 't'}"})
    void aParameterThatIsPartOfAPathDoesNotHideTheInclude(String include) throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"screen\"; }")
                .java("app.Other", "@Controller class Other { @GetMapping(\"/y\") String y() { return \"parts/slot\"; } }")
                .testJava("app.HomeTest", "class HomeTest { @org.junit.jupiter.api.Test void check() {"
                        + " new OrderController().x(); } }")
                .template("screen.html", "<div th:replace=\"~{layout :: page('slot')}\"></div>")
                .template("layout.html", "<div th:fragment=\"page(name)\"><i th:replace=\"" + include + "\"></i></div>")
                .template("parts/slot.html", "").analyze();

        String layout = "file:" + path("layout.html");
        Set<String> includes = project.targets(layout, "template");
        includes.addAll(project.targets(layout, "template-dynamic"));
        assertTrue(includes.contains("parts/slot.html"), includes::toString);
        assertEquals(Set.of("layout.html"), project.targets("file:" + path("screen.html"), "template"));
    }

    @Test
    void lettersThatGrowInLowerCaseDoNotMoveTheEndOfAScript() throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"page\"; }")
                .template("page.html", "<h1>\u0130\u0130\u0130\u0130\u0130\u0130\u0130\u0130\u0130\u0130stanbul</h1>"
                        + "<i th:replace=\"~{part}\"></i><script>'<div>'</SCRIPT >")
                .template("part.html", "").analyze();

        assertEquals(Set.of("part.html"), project.targets("file:" + path("page.html"), "template"));
        assertEquals(Set.of(path("page.html"), path("part.html")), project.files);
    }

    @Test
    void malformedConfigurationMakesTemplatesUnanalyzable() throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"page\"; }").template("page.html", "")
                .resource("application.properties", "a=\\u00zz").analyze();

        assertEquals(Set.of(path("page.html")), project.unanalyzable.keySet());
    }

    @Test
    void readsDecoupledTemplateLogic() throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"page\"; }").template("page.html", "<p id=\"a\"></p>")
                .template("page.th.xml", "<thlogic><attr sel=\"#a\" th:replace=\"~{part}\"/></thlogic>")
                .template("part.html", "").analyze();

        assertEquals(Set.of("part.html"), project.targets("file:" + path("page.html"), "template"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"es", "es_419", "zh_TW_#Hant", "sr__#Latn", "en_US_POSIX", "fil_PH", "form"})
    void freemarkerMayChooseAnyLocalizedSibling(String locale) throws IOException {
        String localized = "notice_" + locale + ".ftlh";
        controller("@GetMapping(\"/x\") String x() { return \"notice\"; }")
                .java("app.Third", "@Controller class Third { @GetMapping(\"/z\") String z() { return \"page\"; } }")
                .java("app.Other", "@Controller class Other { @GetMapping(\"/y\") String y() { return \"notice_" + locale
                        + "\"; } }")
                .template("notice.ftlh", "").template(localized, "").template("page.ftlh", "<#include \"notice.ftlh\">")
                .analyze();

        assertEquals(Set.of("notice.ftlh", localized), views("view"));
        assertEquals(Set.of("notice.ftlh", localized), project.targets("file:" + path("page.ftlh"), "template"));
        assertTrue(project.files.contains(path(localized)));
    }

    @Test
    void anUnderscoreAloneDoesNotExplainATemplate() throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"order\"; }").template("order.ftlh", "")
                .template("order_es_419.ftlh", "").template("order_form.ftlh", "").template("_order.ftlh", "").analyze();

        assertEquals(Set.of("order.ftlh", "order_es_419.ftlh", "order_form.ftlh"), views("view"));
        assertEquals(Set.of(path("order_form.ftlh"), path("_order.ftlh")), project.unknownUsers.keySet());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "@GetMapping(\"/x\") java.util.concurrent.Callable<String> x(String name) { return () -> name; }",
            "@GetMapping(\"/x\") ModelAndView x(java.util.function.Supplier<ModelAndView> s) { return s.get(); }",
            "@GetMapping(\"/x\") Object x(java.util.List<String> names) {"
                    + " return names.stream().map(ModelAndView::new).toList(); }",
            "@org.junit.jupiter.api.Tag(\"library\") String x(String name) { return name; }",
            "org.springframework.web.servlet.function.ServerResponse x(String name) {"
                    + " return org.springframework.web.servlet.function.ServerResponse.ok().render(name); }"})
    void aNameThatIsComputedInAnUnusualPlaceIsNotDropped(String method) throws IOException {
        controller(method).template("slot.html", "");
        project.analyze();

        assertEquals(Set.of("slot.html"), views("view-dynamic"));
    }

    @Test
    void aHelperThatReturnsNullLeadsToTheDefaultName() throws IOException {
        controller("@GetMapping(\"/slot\") String x() { return pick(); } private String pick() { return null; }")
                .template("slot.html", "").analyze();

        assertEquals(Set.of("slot.html"), views("view"));
    }

    @Test
    void resolvesRelativeAndPreprocessedViewNames() throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"a/../b//c\"; }"
                + " @GetMapping(\"/y\") String y() { return \"tabs/__${tab}__ :: body\"; }")
                .template("b/c.html", "").template("tabs/one.html", "").analyze();

        assertEquals(Set.of("b/c.html", "tabs/one.html"), views("view"));
    }

    @Test
    void freemarkerAndMustacheTemplates() throws IOException {
        controller("@GetMapping(\"/x\") String x() { return \"shop/cart\"; }"
                + "@GetMapping(\"/y\") String y() { return \"about\"; }")
                .template("shop/cart.ftlh", "<#include \"row.ftlh\"><#import \"/lib/ui.ftlh\" as ui>")
                .template("shop/row_de.ftlh", "").template("lib/ui.ftlh", "").template("row.ftlh", "")
                .template("about.mustache", "{{> parts/foot}}{{{x}}}{{#a}}{{/a}}").template("parts/foot.mustache", "")
                .analyze();

        assertEquals(Set.of("shop/cart.ftlh", "about.mustache"), views("view"));
        assertEquals(Set.of("shop/row_de.ftlh", "lib/ui.ftlh"),
                project.targets("file:" + path("shop/cart.ftlh"), "template"));
        assertEquals(Set.of("parts/foot.mustache"), project.targets("file:" + path("about.mustache"), "template"));
        assertEquals(Set.of(path("row.ftlh")), project.unknownUsers.keySet());
    }
}
