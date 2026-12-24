package com.example.shapes;

final class Checks {

    private Checks() {
    }

    static void positive(double value, String name) {
        if (!(value > 0)) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }
}
