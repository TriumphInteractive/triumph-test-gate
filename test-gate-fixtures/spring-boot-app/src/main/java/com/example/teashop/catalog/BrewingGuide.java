package com.example.teashop.catalog;

/** Temperature and time for each kind of tea. */
public enum BrewingGuide {

    GREEN(75, 2),
    BLACK(95, 4),
    WHITE(80, 3);

    private final int celsius;
    private final int minutes;

    BrewingGuide(int celsius, int minutes) {
        this.celsius = celsius;
        this.minutes = minutes;
    }

    public static BrewingGuide forKind(String kind) {
        return valueOf(kind.toUpperCase());
    }

    public String instructions() {
        return minutes + " min at " + celsius + " C";
    }
}
