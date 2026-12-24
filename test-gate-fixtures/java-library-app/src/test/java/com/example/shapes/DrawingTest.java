package com.example.shapes;

import java.util.Optional;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DrawingTest {

    @Test
    void addsUpAreas() {
        assertEquals(9, new Drawing().add(new Rectangle(2, 3)).add(new Triangle(2, 3)).totalArea());
    }

    @Test
    void findsTheLargestShape() {
        assertEquals(Optional.of(new Rectangle(2, 3)),
                new Drawing().add(new Triangle(2, 3)).add(new Rectangle(2, 3)).largest());
        assertEquals(Optional.empty(), new Drawing().largest());
    }
}
