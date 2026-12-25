package com.example.teashop.print;

import java.util.List;
import java.util.stream.Stream;

import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** A tool next to the shop that prints price labels. It starts a context of its own and closes it when it is done. */
public final class PrintShop {

    private PrintShop() {
    }

    public static List<String> print(String... teas) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(PrintShopBeans.class)) {
            Paper paper = context.getBean(Paper.class);
            return Stream.of(teas).map(tea -> tea + " on " + paper.size()).toList();
        }
    }
}
