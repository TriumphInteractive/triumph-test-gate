package com.example.shapes;

/** A plane figure. */
public interface Shape {

    double area();

    default String describe() {
        return getClass().getSimpleName() + " of " + Units.format(area());
    }
}
