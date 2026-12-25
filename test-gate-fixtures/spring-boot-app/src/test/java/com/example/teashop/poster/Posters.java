package com.example.teashop.poster;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** One context for all poster tests, started by the first one, as some suites do it without the help of Spring. */
final class Posters {

    private static AnnotationConfigApplicationContext context;

    private Posters() {
    }

    static synchronized Poster poster() {
        if (context == null) {
            context = new AnnotationConfigApplicationContext();
            context.getEnvironment().setActiveProfiles("poster");
            context.scan("com.example.teashop.poster");
            context.refresh();
        }
        return context.getBean(Poster.class);
    }
}
