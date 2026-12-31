package com.example.nursery.catalog;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** Runs with the project catalog, not with the gate of the application. */
class PriceCalculatorTest {

    @Test
    void fivePlantsCostLess() {
        assertEquals(450, new PriceCalculator().total(new Plant("A", "Aster", 100, 20), 5));
    }
}
