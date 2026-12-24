package com.triumphinteractive.testgate.spring.graph;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TemplateReferencesTest {

    @org.junit.jupiter.api.Test
    void aTemplateThatTheScanCannotReadMayIncludeAnything() {
        String nested = "<b " + "a='x' ".repeat(200_000) + "th:replace=\"~{part}\">";
        var source = new TemplateReferences.Source("id", TemplateSettings.Engine.THYMELEAF, "x.html", Set.of("x"), nested);
        var result = TemplateReferences.find(List.of(source), names -> false).get("id");
        assertEquals(result.problem() == null ? "part" : ViewPattern.ANY.text(), result.patterns().iterator().next().text());
    }

    /** In the expected names, {@code *} is a wildcard, {@code -} means nothing, and spaces separate names. */
    private static void check(TemplateSettings.Engine engine, String content, String expected) {
        TreeSet<String> found = new TreeSet<>();
        TemplateReferences.find(List.of(new TemplateReferences.Source("id", engine, "shop/cart.ftlh",
                        Set.of("shop/cart.ftlh"), content)), names -> false).get("id").patterns()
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
            <a th:replace="~{'a/' + ${x} :: y}">                       ^ * a/*
            <a th:replace="~{|a/${x}/b| :: y}">                        ^ * a/*/b
            <a th:replace="~{__${x}__/b :: y}">                        ^ * */b
            <a th:replace="${x} ? ~{a :: b} : ~{c :: d}">              ^ a c
            <a th:replace="${x} ? ~{a :: b} : _">                      ^ a
            <a th:replace="${x} ?: ~{a :: b}">                         ^ * a
            <a th:replace="~{base :: page(~{::title}, ~{side :: s})}"> ^ base side
            <a th:with="f=~{a :: b}">                                  ^ a
            <a th:replace="~{&#39;a/&#39; + ${x}}">                    ^ * a/*
            <a th:replace="~{${x} ? 'a' : 'b'}">                       ^ *
            <a th:fragment="p(t, c)"><b th:replace="${c}"/></a>          ^ -
            <a th:fragment='p(t, c)'><br><b th:replace="~{${c}}"/></a>   ^ -
            <a th:fragment="p(t, c)"><b th:replace="${c} ?: ~{}"/></a>   ^ -
            <a th:fragment="p(t, c)" th:replace="${c}"></a>              ^ -
            <a th:fragment="p(t, c)"><b th:replace="${d}"/></a>          ^ *
            <a th:fragment="p(t, c)"></a><b th:replace="${c}"/>          ^ *
            <a th:fragment="p(t, c)"></a><b th:replace="~{${c} :: x}"/>  ^ *
            <a th:fragment="p(t, c)"/><b th:replace="${c}"/>             ^ *
            <a th:fragment="p(t, c)"><b th:replace="${c}"/>              ^ *
            <a th:fragment="p(t, c)"><i><b th:replace="${c}"/></a>       ^ *
            <p th:fragment="p(t, c)">x<p th:replace="${c}"></p></p>      ^ *
            <!-- <a th:fragment="p(c)"> --><b th:replace="${c}"/></a>    ^ *
            <a th:fragment="p(c)"><i th:fragment="q"><b th:replace="${c}"/></i></a>            ^ *
            <a th:fragment="p(c)"><i th:with="c=${view}"><b th:replace="${c}"/></i></a>        ^ *
            <a th:fragment="p(c)"><i th:each="c : ${views}"><b th:replace="${c}"/></i></a>     ^ *
            <a th:fragment="p(c)"><b th:replace="${c}"/></a><i th:insert="~{:: p}"/>           ^ *
            <a th:fragment="p(c)"><b th:replace="${c}"/></a><i th:insert="~{:: p(~{x :: y})}"/> ^ x
            <a th:fragment="p(c)"><b th:replace="${c}"/></a><i th:insert="~{:: #main}"/>       ^ *
            <main><a th:fragment="p(c)"><b th:replace="${c}"/></a></main><i th:insert=":: main"/> ^ *
            <a th:fragment="p(c)"><i><b th:replace="${c}"/></i></a><a th:insert=":: i"/>       ^ *
            <a th:fragment="p(c)"><b th:replace="${c}"/></a><a th:insert=":: a"/>              ^ *
            <a th:fragment="p(c)"><b th:replace="${c}"/></a><i th:fragment="q"/><a th:insert=":: q"/> ^ -
            <a th:fragment="p(t, c)"><b th:replace="${c}"/></a><a th:replace="~{x :: p(${t1}, ~{::m})}"/>    ^ x
            <a th:fragment="p(t, c)"><b th:replace="${c}"/></a><a th:replace="~{x :: p('y', 'z')}"/>         ^ x z
            <a th:fragment="p(t, c)"><b th:replace="${c}"/></a><a th:replace="~{x :: p(':)', ${view})}"/>    ^ x *
            <a th:fragment="p(t, c)"><b th:replace="${c}"/></a><a th:replace="~{x :: p(c=${view}, t='y')}"/> ^ x *
            <a th:fragment="p(c)"><b th:replace="~{|a/${c}|}"/></a>        ^ * a/*
            <a th:fragment="p(c)"><b th:replace="~{|a/${c}|}"/></a><a th:replace="~{x :: p('y')}"/>       ^ a/y x y
            <a th:fragment="p(c)"><b th:replace="~{'a/' + ${c} + '/b'}"/></a><a th:replace="~{x :: p(c='y/z')}"/> ^ a/y/z/b x y/z
            <a th:fragment="p(c)"><b th:replace="|a/${c}|"/></a><a th:replace="~{x :: p('y')}"/><a th:replace="~{x :: p('z')}"/> ^ a/y a/z x y z
            <a th:fragment="p(c)"><b th:replace="|a/${c}|"/></a><a th:replace="~{x :: p('y')}"/><a th:replace="~{x :: p(${v})}"/> ^ * a/* x y
            <a th:fragment="p(c)"><b th:replace="|a/${c}|"/></a><a th:replace="~{x :: p('y/../z')}"/>     ^ * a/* x z
            <a th:fragment="p(c)"><b th:replace="|a/${c}|"/></a><a th:replace="~{x :: p('./y')}"/>        ^ * a/* x y
            <a th:fragment="p(c)"><b th:replace="|a/${c}|"/></a><a th:replace="~{x :: p('/y')}"/>         ^ * a/* x y
            <a th:fragment="p(c)"><b th:replace="|a/${c}|"/></a><a th:replace="~{x :: p('')}"/>           ^ * a/* x
            <a th:fragment="p(c, d)"><b th:replace="|a/${c}/${d}|"/></a><a th:replace="~{x :: p('y', '..')}"/> ^ * a/y/* x y
            <a th:fragment="p(t, c)"><b th:replace="${c}"/></a><a th:insert="~{:: p('y')}"/>              ^ *
            <a th:replace="&#126;{a}">                                 ^ a
            <a th:replace="~&lcub;a&#125;">                            ^ a
            <a th:with="f=&#x7E;&#x7B;a :: b}">                        ^ a
            <a th:replace="~{a&#47;b}">                                ^ a/b
            <a th:replace="~{'a&uuml;' :: b}">                         ^ * a*
            <a th:fragment="p(c)"><b th:replace="${x} ? ${c} : _"/></a>    ^ -
            <a th:fragment="p(t, c)"><b th:replace="${c}"/></a><a th:replace="~{x :: p(|a, b|, ${view})}"/> ^ x *
            <a th:fragment="p(t, c)"><b th:replace="${c}"/></a><a th:replace="~{x :: p(|it's|, ${view})}"/> ^ *
            <a th:fragment="p(t, c)"><b th:replace="${c}"/></a><a th:replace="~{x :: p(|:)|, ${view})}"/> ^ x *
            <script></script<b th:replace="~{a}"/>                     ^ a
            <a th:replace="~{./a/../b//c :: y}">                       ^ b/c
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
            <#include "a/${x}.ftlh">                       | * shop/a/*.ftlh
            <#include "/a/" + x.y + ".ftlh">               | * a/*.ftlh
            <#include x>                                   | *
            <#include "">                                  | *
            <#include "a\\x2Fb.ftlh">                      | *
            <#include "a&#47;b.ftlh">                      | shop/a&#47;b.ftlh
            <#include "*/${x}/foot.ftlh">                  | * **/foot.ftlh
            <#include "/a${x}/../b.ftlh">                  | *
            <@include_page path=x/>                        | *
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
