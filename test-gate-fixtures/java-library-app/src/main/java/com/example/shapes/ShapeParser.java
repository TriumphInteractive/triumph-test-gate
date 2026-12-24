package com.example.shapes;

/** Reads shapes such as {@code circle 2} or {@code rectangle 2x3}. */
public final class ShapeParser {

    public Shape parse(String text) {
        String[] words = text.strip().split("\\s+");
        if (words.length != 2) {
            throw new IllegalArgumentException("Expected a kind and a size: " + text);
        }
        String[] sizes = words[1].split("x");
        return switch (words[0]) {
            case "circle" -> new Circle(number(sizes, 0));
            case "rectangle" -> new Rectangle(number(sizes, 0), number(sizes, 1));
            case "triangle" -> new Triangle(number(sizes, 0), number(sizes, 1));
            default -> throw new IllegalArgumentException("Unknown shape: " + words[0]);
        };
    }

    private static double number(String[] sizes, int index) {
        if (index >= sizes.length) {
            throw new IllegalArgumentException("Missing size " + (index + 1));
        }
        return Double.parseDouble(sizes[index]);
    }
}
