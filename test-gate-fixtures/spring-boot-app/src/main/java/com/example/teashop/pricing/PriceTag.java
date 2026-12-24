package com.example.teashop.pricing;

import java.util.Locale;

public final class PriceTag {

    private final int cents;

    public PriceTag(int cents) {
        this.cents = cents;
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "%s %d.%02d", Currencies.symbol("EUR"), cents / 100, cents % 100);
    }
}
