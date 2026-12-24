package com.example.shapes;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CircleTest {

    @Test
    void areaGrowsWithTheSquareOfTheRadius() {
        assertEquals(12.566, new Circle(2).area(), 0.001);
    }

    @Test
    void describesItself() {
        assertEquals("Circle of 3.14 m2", new Circle(1).describe());
    }

    @Test
    void rejectsNothing() {
        assertThrows(IllegalArgumentException.class, () -> new Circle(0));
    }
}
