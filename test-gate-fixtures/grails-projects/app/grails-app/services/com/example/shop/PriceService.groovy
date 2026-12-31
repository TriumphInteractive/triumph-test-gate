package com.example.shop

import com.example.reviews.StarScale

/** Good products cost one more. */
class PriceService {

    static transactional = false

    StarScale scale = new StarScale()

    int price(String name) {
        name == 'kettle' ? 30 : 12
    }

    int rated(String name, int stars) {
        price(name) + (scale.word(stars) == 'good' ? 1 : 0)
    }
}
