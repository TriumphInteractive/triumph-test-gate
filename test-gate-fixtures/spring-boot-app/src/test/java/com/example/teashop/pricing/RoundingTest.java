package com.example.teashop.pricing;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RoundingTest {

    @Test
    void roundsHalfUp() {
        assertEquals(3, Rounding.percentOf(5, 50));
        assertEquals(2, Rounding.percentOf(5, 49));
    }
}
