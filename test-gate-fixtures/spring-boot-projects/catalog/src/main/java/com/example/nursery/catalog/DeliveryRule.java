package com.example.nursery.catalog;

public interface DeliveryRule {

    boolean matches(Plant plant);

    String way();

    default String note() {
        return "Delivered by " + way();
    }
}
