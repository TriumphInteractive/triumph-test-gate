package com.example.reviews

class StrictStarScale extends StarScale {

    @Override
    String word(int stars) {
        stars == 5 ? 'good' : 'fair'
    }
}
