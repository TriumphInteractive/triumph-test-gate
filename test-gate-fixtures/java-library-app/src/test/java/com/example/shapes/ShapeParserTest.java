package com.example.shapes;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ShapeParserTest {

    private final ShapeParser parser = new ShapeParser();

    @Test
    void readsEveryShape() {
        assertEquals(new Circle(2), parser.parse("circle 2"));
        assertEquals(new Rectangle(2, 3), parser.parse(" rectangle  2x3 "));
        assertEquals(new Triangle(4, 5), parser.parse("triangle 4x5"));
    }

    @Test
    void explainsWhatIsWrong() {
        assertEquals("Unknown shape: star", message("star 5"));
        assertEquals("Missing size 2", message("rectangle 5"));
        assertEquals("Expected a kind and a size: circle", message("circle"));
    }

    private String message(String text) {
        return assertThrows(IllegalArgumentException.class, () -> parser.parse(text)).getMessage();
    }
}
