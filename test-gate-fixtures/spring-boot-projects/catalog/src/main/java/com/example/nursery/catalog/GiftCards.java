package com.example.nursery.catalog;

public class GiftCards {

    private final String greeting;

    GiftCards(String greeting) {
        this.greeting = greeting;
    }

    public String text(String name) {
        return greeting + ", " + name;
    }
}
