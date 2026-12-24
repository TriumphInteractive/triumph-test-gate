package com.example.store;

public final class QuantityRule {

    private QuantityRule() {
    }

    public static void check(int quantity) {
        if (quantity < 1 || quantity > StoreLimits.MAX_QUANTITY) {
            throw new IllegalArgumentException("Quantity out of range: " + quantity);
        }
    }
}
