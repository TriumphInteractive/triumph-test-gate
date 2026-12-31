package com.example.nursery.catalog;

/** Only {@link PotAdvice} uses it. */
final class PotSize {

    private PotSize() {
    }

    static int liters(Plant plant) {
        return Math.max(1, plant.height() / 20);
    }
}
