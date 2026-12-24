package com.example.teashop.pricing;

import java.util.Map;

public final class Currencies {

    /** Filled by a static initializer, unlike the constants in {@link Discounts}. */
    private static final Map<String, String> SYMBOLS = Map.of("EUR", "EUR", "USD", "$");

    private Currencies() {
    }

    public static String symbol(String code) {
        return SYMBOLS.getOrDefault(code, code);
    }
}
