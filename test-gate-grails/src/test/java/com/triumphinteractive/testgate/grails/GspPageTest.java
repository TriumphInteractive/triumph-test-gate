package com.triumphinteractive.testgate.grails;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class GspPageTest {

    private static final Views VIEWS = new Views(List.of("index", "_menu", "order/show", "order/_row",
            "order/parts/_total", "product/_row", "shared/_footer", "shared/_header", "layouts/main", "layouts/plain"));

    @Test
    void attributesMayContainExpressionsWithQuotesAndTags() {
        GspPage page = GspPage.parse("""
                <g:render model="${[a: "x>y", b: [c: '}']]}" template="/shared/footer"/>
                <a href="<g:createLink action='x'/>" class="${b ? 'x' : "y"}">text</a>
                <div <g:if test="${a > 1}">hidden</g:if>></div>
                """);
        assertEquals(Set.of(Name.literal("/shared/footer")), page.templates);
        assertTrue(page.tags.contains(new GspPage.Tag("g", Name.literal("createLink"))));
    }

    @Test
    void commentsAreIgnored() {
        GspPage page = GspPage.parse("""
                <%-- <g:render template="a"/> --%> %{-- <g:render template="b"/> --}%
                <!-- <g:render template="c"/> -->
                """);
        assertEquals(Set.of(Name.literal("c")), page.templates);
    }

    @Test
    void methodCallsInExpressionsAndScriptlets() {
        GspPage page = GspPage.parse("""
                ${render(template: '/shared/header', model: [a: b(1)])}
                <% out << g.render(template: "row", model: [:]) %>
                <%= tmpl.menu() %> ${g.include(controller: 'order', action: 'show')}
                ${store.price(amount: 3)} ${panel(title: 'x')}
                """);
        assertEquals(Set.of(Name.literal("/shared/header"), Name.literal("row"), Name.literal("menu")), page.templates);
        assertEquals(Set.of(Name.literal("order")), page.controllers);
        assertTrue(page.tags.contains(new GspPage.Tag("store", Name.literal("price"))));
        assertTrue(page.tags.contains(new GspPage.Tag("g", Name.literal("panel"))));
    }

    @Test
    void layouts() {
        GspPage page = GspPage.parse("""
                <meta content="main" name="layout"/><meta name="viewport" content="x">
                <g:applyLayout name="plain" template="/shared/footer">x</g:applyLayout>
                """);
        assertTrue(page.namesLayout);
        assertEquals(Set.of(Name.literal("main"), Name.literal("plain")), page.layouts);
        assertEquals(Set.of(Name.literal("/shared/footer")), page.templates);
        assertFalse(GspPage.parse("<p>name=\"layout\"</p>").namesLayout);
    }

    @Test
    void dynamicNamesKeepTheirFixedPart() {
        assertEquals(Set.of(new Name("/shared/", true)),
                GspPage.parse("<g:render template=\"/shared/${kind}\"/>").templates);
        assertEquals(Set.of(Name.ANY), GspPage.parse("<g:render template=\"${name}\"/>").templates);
        assertEquals(Set.of(Name.ANY), GspPage.parse("${render(template: name)}").templates);
        assertEquals(Set.of(Name.ANY), GspPage.parse("${render(template: 'a' + b)}").templates);
        assertEquals(Set.of(Name.ANY), GspPage.parse("${render(arguments)}").templates);
        assertEquals(Set.of(new Name("row", true)), GspPage.parse("${render(template: \"row$n\")}").templates);
        assertEquals(Set.of(Name.ANY), GspPage.parse("<meta name='layout' content='${x}'/>").layouts);
    }

    @Test
    void textForTheBrowserIsNoCode() {
        GspPage page = GspPage.parse("""
                <script>grid.render(data); loader.include(module); store.price(1);</script>
                <p>include the page: x</p> <g:link controller="order">x</g:link>
                <g:if test="${a}">render(template: 'text')</g:if>
                <% out << render(template: 'scriptlet', body: { %>text<% }) %>
                <a title="${render(template: 'expression')}"><g:if test="render(template: 'attribute')">x</g:if></a>
                """);
        assertEquals(Set.of(Name.literal("scriptlet"), Name.literal("expression"), Name.literal("attribute")),
                page.templates);
        assertEquals(Set.of(), page.views);
        assertEquals(Set.of(), page.controllers);
        assertFalse(page.tags.contains(new GspPage.Tag("store", Name.literal("price"))));
        assertEquals(Set.of(Name.ANY), GspPage.parse("text ${x + ' render(it)").templates);
    }

    @Test
    void aScriptletInANameIsAnExpression() {
        assertEquals(Set.of(new Name("/shared/", true)),
                GspPage.parse("<g:render template=\"/shared/<%= kind %>\"/>").templates);
    }

    @Test
    void lettersThatGrowInLowerCaseDoNotMoveOffsets() {
        assertEquals(Set.of(Name.literal("a")),
                GspPage.parse("<h1>\u0130\u0130\u0130</h1><script></script><g:render TEMPLATE=\"a\"/>").templates);
    }

    @Test
    void anUnfinishedTagIsAnError() {
        assertThrows(IllegalArgumentException.class, () -> GspPage.parse("<g:render template=\"x"));
    }

    @Test
    void namesResolveToFiles() {
        assertEquals(Set.of("order/_row"), VIEWS.templates(Name.literal("row"), "order"));
        assertEquals(Set.of("order/_row", "product/_row"), VIEWS.templates(Name.literal("row"), Views.ANY_CONTEXT));
        assertEquals(Set.of("order/parts/_total"), VIEWS.templates(Name.literal("parts/total"), "order"));
        assertEquals(Set.of("shared/_footer"), VIEWS.templates(Name.literal("/shared/footer"), "order"));
        assertEquals(Set.of("shared/_footer"), VIEWS.templates(Name.literal("../shared/footer"), "order"));
        assertEquals(Set.of("_menu"), VIEWS.templates(Name.literal("menu"), "order"));
        assertEquals(Set.of("order/show"), VIEWS.views(Name.literal("show"), "order"));
        assertEquals(Set.of("order/show"), VIEWS.views(Name.literal("/WEB-INF/grails-app/views/order/show.gsp"), ""));
        assertEquals(Set.of("layouts/main"), VIEWS.layouts(Name.literal("main")));
    }

    @Test
    void dynamicNamesResolveToEveryCandidate() {
        assertEquals(Set.of("shared/_footer", "shared/_header"),
                VIEWS.templates(new Name("/shared/", true), "order"));
        assertEquals(Set.of("shared/_footer"), VIEWS.templates(new Name("/shared/foo", true), "order"));
        assertEquals(Set.of("_menu", "order/_row", "order/parts/_total", "product/_row", "shared/_footer",
                "shared/_header"), VIEWS.templates(Name.ANY, "order"));
        assertEquals(Set.of("layouts/main", "layouts/plain"), VIEWS.layouts(Name.ANY));
    }
}
