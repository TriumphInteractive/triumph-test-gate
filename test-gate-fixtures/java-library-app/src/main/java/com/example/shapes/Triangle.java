package com.example.shapes;

public record Triangle(double base, double height) implements Shape {

    public Triangle {
        Checks.positive(base, "base");
        Checks.positive(height, "height");
    }

    @Override
    public double area() {
        return base * height / 2;
    }

    @Override
    public String describe() {
        return "Triangular " + Units.format(area());
    }
}
