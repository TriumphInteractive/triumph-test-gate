package com.example.shapes;

public record Rectangle(double width, double height) implements Shape {

    public Rectangle {
        Checks.positive(width, "width");
        Checks.positive(height, "height");
    }

    @Override
    public double area() {
        return width * height;
    }

    public boolean square() {
        return width == height;
    }
}
