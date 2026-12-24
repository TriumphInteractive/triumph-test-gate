package com.example.shapes;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TriangleTest {

    @Test
    void area() {
        assertEquals(3, new Triangle(2, 3).area());
    }

    @Test
    void hasItsOwnDescription() {
        assertEquals("Triangular 3.00 m2", new Triangle(2, 3).describe());
    }
}
