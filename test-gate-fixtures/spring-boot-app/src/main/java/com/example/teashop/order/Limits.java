package com.example.teashop.order;

final class Limits {

    private Limits() {
    }

    static void rejectAbove(int value, int maximum) {
        if (value > maximum) {
            throw new OrderRejectedException("At most " + maximum + " packs per order");
        }
    }
}
