package com.example.shapes;

public record Circle(double radius) implements Shape {

    public Circle {
        Checks.positive(radius, "radius");
    }

    @Override
    public double area() {
        return Math.PI * radius * radius;
    }
}
