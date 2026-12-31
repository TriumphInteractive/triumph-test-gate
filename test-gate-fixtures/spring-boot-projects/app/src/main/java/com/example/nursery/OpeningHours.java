package com.example.nursery;

/** Uses nothing of the project catalog. */
public class OpeningHours {

    public boolean open(int hour) {
        return hour >= 9 && hour < 18;
    }
}
