package com.example.nursery.catalog;

public class PotAdvice {

    public String advise(Plant plant) {
        return PotSize.liters(plant) + " liters";
    }
}
