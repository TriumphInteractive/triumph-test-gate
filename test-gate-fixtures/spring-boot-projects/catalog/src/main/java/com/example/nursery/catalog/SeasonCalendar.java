package com.example.nursery.catalog;

import jakarta.annotation.PostConstruct;

/** A bean of {@link CatalogConfiguration} that does its work while the application starts. */
public class SeasonCalendar {

    private String banner;

    @PostConstruct
    void prepare() {
        banner = "Planting time: " + months();
    }

    private static String months() {
        return "March to May";
    }

    public String banner() {
        return banner;
    }
}
