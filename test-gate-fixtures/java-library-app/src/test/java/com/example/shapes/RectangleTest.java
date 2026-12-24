package com.example.shapes;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RectangleTest {

    @Test
    void area() {
        assertEquals(6, new Rectangle(2, 3).area());
    }

    @Test
    void square() {
        assertTrue(new Rectangle(2, 2).square());
        assertFalse(new Rectangle(2, 3).square());
    }
}
