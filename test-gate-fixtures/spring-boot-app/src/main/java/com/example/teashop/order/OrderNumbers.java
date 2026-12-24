package com.example.teashop.order;

public final class OrderNumbers {

    private OrderNumbers() {
    }

    public static String format(int year, int sequence) {
        return String.format("T%d-%05d", year, sequence);
    }
}
