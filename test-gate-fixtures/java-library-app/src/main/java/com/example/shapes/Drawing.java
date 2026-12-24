package com.example.shapes;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

public final class Drawing {

    private final List<Shape> shapes = new ArrayList<>();

    public Drawing add(Shape shape) {
        shapes.add(shape);
        return this;
    }

    public double totalArea() {
        return shapes.stream().mapToDouble(Shape::area).sum();
    }

    public Optional<Shape> largest() {
        return shapes.stream().max(Comparator.comparingDouble(Shape::area));
    }

    public List<Shape> shapes() {
        return List.copyOf(shapes);
    }
}
