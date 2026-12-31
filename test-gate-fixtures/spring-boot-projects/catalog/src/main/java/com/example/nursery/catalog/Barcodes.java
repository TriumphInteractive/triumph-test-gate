package com.example.nursery.catalog;

/** For the till. The application does not use it. */
public class Barcodes {

    public String of(Plant plant) {
        return "4" + plant.code().hashCode();
    }
}
