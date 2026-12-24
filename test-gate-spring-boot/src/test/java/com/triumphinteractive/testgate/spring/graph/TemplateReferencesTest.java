package com.triumphinteractive.testgate.spring.graph;

import java.util.List;
import java.util.TreeSet;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TemplateReferencesTest {

    /** In the expected names, {@code *} is a wildcard, {@code -} means nothing, and spaces separate names. */
    private static void check(TemplateSettings.Engine engine, String content, String expected) {
        TreeSet<String> found = new TreeSet<>();
        TemplateReferences.find(engine, "shop/cart.ftlh", content, TemplateReferences.templateParameters(List.of(content)))
                .forEach(pattern -> found.add(pattern.text().replace(ViewPattern.WILDCARD, '*')));
        assertEquals(expected == null || expected.equals("-") ? new TreeSet<>() : new TreeSet<>(List.of(expected.split(" "))), found, content);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '^', quoteCharacter = '\u0002', textBlock = """
            <a th:replace="~{parts/nav :: nav}">                       ^ parts/nav
            <a data-th-insert='parts/nav::nav'>                        ^ parts/nav
            <a th:include="parts/nav">                                 ^ parts/nav
            <a th:replace=parts/nav>                                   ^ *
            <html layout:decorate="~{layouts/main}">                   ^ layouts/main
            <html data-layout-decorate="~{layouts/main(title='x')}">   ^ layouts/main
            <a th:replace="~{:: local}">                               ^ -
            <a th:replace="~{this :: local}">                          ^ -
            <a th:replace="~{}">                                       ^ -
            <a th:replace="${x}">                                      ^ *
            <a th:replace="~{${x} :: y}">                              ^ *
            <a th:replace="~{'a/' + ${x} :: y}">                       ^ a/*
            <a th:replace="~{|a/${x}/b| :: y}">                        ^ a/*/b
            <a th:replace="~{__${x}__/b :: y}">                        ^ */b
            <a th:replace="${x} ? ~{a :: b} : ~{c :: d}">              ^ a c
            <a th:replace="${x} ? ~{a :: b} : _">                      ^ a
            <a th:replace="${x} ?: ~{a :: b}">                         ^ * a
            <a th:replace="~{base :: page(~{::title}, ~{side :: s})}"> ^ base side
            <a th:with="f=~{a :: b}">                                  ^ a
            <a th:replace="~{&#39;a/&#39; + ${x}}">                    ^ a/*
            <a th:replace="~{${x} ? 'a' : 'b'}">                       ^ *
            <a th:fragment="p(t, c)"><a th:replace="${c}">             ^ -
            <a th:fragment="p(t, c)"><a th:replace="~{${c}}">          ^ -
            <a th:fragment="p(t, c)"><a th:replace="${c} ?: ~{}">      ^ -
            <a th:fragment="p(t, c)"><a th:replace="${d}">             ^ *
            <a th:fragment="p(t, c)"><a th:replace="${c}"><a th:replace="~{x :: p(${t1}, ~{::m})}">    ^ x
            <a th:fragment="p(t, c)"><a th:replace="${c}"><a th:replace="~{x :: p('y', 'z')}">         ^ x z
            <a th:fragment="p(t, c)"><a th:replace="${c}"><a th:replace="~{x :: p(c=${view}, t='y')}"> ^ x *
            <a href="x" th:text="${y}">                                ^ -
            """)
    void thymeleaf(String content, String expected) {
        check(TemplateSettings.Engine.THYMELEAF, content, expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '\u0002', textBlock = """
            <#include "row.ftlh">                          | shop/row.ftlh
            <#include "/row.ftlh"/>                        | row.ftlh
            <#include '../lib/row.ftlh' ignore_missing=true> | lib/row.ftlh
            [#import "ui.ftlh" as ui]                      | shop/ui.ftlh
            <#include "a/${x}.ftlh">                       | shop/a/*.ftlh
            <#include "/a/" + x.y + ".ftlh">               | a/*.ftlh
            <#include x>                                   | *
            <#include x?then("a", "b")>                    | *
            <#include "*/foot.ftlh">                       | *foot.ftlh
            <#assign t = .get_optional_template("a.ftlh")> | shop/a.ftlh
            <#if x??>y</#if>                               |
            """)
    void freemarker(String content, String expected) {
        check(TemplateSettings.Engine.FREEMARKER, content, expected);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '\u0002', textBlock = """
            {{>row}}{{< base }}{{/base}} | row base
            {{> *name}}                  | *
            {{=<% %>=}}<%> row %>        | *
            {{name}} {{{html}}}          |
            """)
    void mustache(String content, String expected) {
        check(TemplateSettings.Engine.MUSTACHE, content, expected);
    }
}
