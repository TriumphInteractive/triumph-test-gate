package com.example.shapes;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UnitsTest {

    @Test
    void roundsToTwoDecimals() {
        assertEquals("1.24 m2", Units.format(1.236));
    }
}
