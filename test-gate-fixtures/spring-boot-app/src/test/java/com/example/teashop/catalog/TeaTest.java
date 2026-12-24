package com.example.teashop.catalog;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeaTest {

    @Test
    void isSoldOutWithoutStock() {
        assertTrue(new Tea(1, "A", "green", 100, 0).soldOut());
        assertFalse(new Tea(1, "A", "green", 100, 1).soldOut());
    }
}
