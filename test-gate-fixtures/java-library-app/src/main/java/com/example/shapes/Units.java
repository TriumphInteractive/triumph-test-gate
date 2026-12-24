package com.example.shapes;

import java.util.Locale;

public final class Units {

    /** Compile-time constants: the compiler copies them into every class that uses them. */
    public static final String SYMBOL = "m2";
    public static final int DECIMALS = 2;

    private Units() {
    }

    public static String format(double area) {
        return String.format(Locale.ROOT, "%." + DECIMALS + "f %s", area, SYMBOL);
    }
}
