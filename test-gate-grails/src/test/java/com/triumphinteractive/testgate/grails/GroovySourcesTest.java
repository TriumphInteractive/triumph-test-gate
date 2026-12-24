package com.triumphinteractive.testgate.grails;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class GroovySourcesTest {

    @Test
    void mappingForms() {
        List<UrlMapping> mappings = GroovySources.urlMappings("""
                package a
                class UrlMappings {
                    static mappings = {
                        "/$controller/$action?/$id?(.$format)?" { constraints { } }
                        "/about"(view: '/shared/about')
                        group "/api", {
                            "/books/$id"(controller: 'book', action: 'show', method: 'GET')
                            post "/books"(controller: 'book')
                        }
                        "/late" {
                            controller = 'late'
                        }
                        "/any"(controller: someVariable)
                        "/authors"(resources: 'author')
                        name home: "/home"(controller: 'home')
                        "404"(view: '/notFound')
                    }
                }
                """);
        assertTrue(mappings.get(0).hasControllerVariable());
        assertTrue(mappings.contains(new UrlMapping("*", "/about", null, Name.literal("/shared/about"))));
        assertTrue(mappings.contains(new UrlMapping("GET", "/api/books/$id", Name.literal("book"), null)));
        assertTrue(mappings.contains(new UrlMapping("POST", "/api/books", Name.literal("book"), null)));
        assertTrue(mappings.contains(new UrlMapping("*", "/late", Name.literal("late"), null)));
        assertTrue(mappings.contains(new UrlMapping("*", "/any", Name.ANY, null)));
        assertTrue(mappings.contains(new UrlMapping("*", "/authors/**", Name.literal("author"), null)));
        assertTrue(mappings.contains(new UrlMapping("*", "/home", Name.literal("home"), null)));
        assertTrue(mappings.contains(new UrlMapping("*", "404", null, Name.literal("/notFound"))));
    }

    @Test
    void anUnusualClassIsAnError() {
        assertThrows(IllegalArgumentException.class, () -> GroovySources.urlMappings("class UrlMappings { }"));
        assertThrows(IllegalArgumentException.class, () -> GroovySources.urlMappings("class {"));
    }

    @Test
    void pathsMatchPatterns() {
        UrlMapping standard = new UrlMapping("*", "/$controller/$action?/$id?(.$format)?", null, null)
                .forController("order");
        assertTrue(standard.matches("/order"));
        assertTrue(standard.matches("/order/show/3.json"));
        assertTrue(standard.matches("http://localhost:8080/order/show?x=1"));
        assertTrue(standard.matches("/order/show/"));
        assertFalse(standard.matches("/orders"));
        assertFalse(standard.matches("order"));
        UrlMapping sku = new UrlMapping("*", "/products/$sku", null, null);
        assertTrue(sku.matches("/products/A-1"));
        assertTrue(sku.matches("/products/"));
        assertFalse(sku.matches("/products/A/B"));
        assertTrue(new UrlMapping("*", "/files/**", null, null).matches("/files/a/b"));
    }

    @Test
    void beansWithTypes() {
        assertEquals(Map.of("clock", "FixedClock", "mailer", "com.example.Mailer"), GroovySources.beans("""
                import com.example.FixedClock
                beans = {
                    clock(FixedClock) { zone = 'UTC' }
                    mailer(com.example.Mailer, 'host')
                }
                """));
    }
}
