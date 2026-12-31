package com.example.shop;

import com.example.reviews.ReviewLimits;

public class StarRule {

    public boolean accepts(int stars) {
        return stars >= 1 && stars <= ReviewLimits.MOST_STARS;
    }
}
