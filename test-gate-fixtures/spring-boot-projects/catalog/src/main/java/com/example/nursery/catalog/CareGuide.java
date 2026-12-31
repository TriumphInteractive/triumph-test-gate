package com.example.nursery.catalog;

public class CareGuide {

    public String watering(Plant plant) {
        return plant.height() > 100 ? "once a week" : "every day";
    }

    public String light(Plant plant) {
        return "half shade";
    }
}
