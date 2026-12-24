package com.example.teashop.pricing;

public final class Rounding {

    private Rounding() {
    }

    /** Rounds half up. */
    public static int percentOf(int cents, int percent) {
        return (cents * percent + 50) / 100;
    }
}
