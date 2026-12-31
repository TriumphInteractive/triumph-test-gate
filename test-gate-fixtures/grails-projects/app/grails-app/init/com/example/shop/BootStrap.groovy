package com.example.shop

import com.example.reviews.Review

class BootStrap {

    def init = {
        Review.withTransaction {
            new Review(product: 'kettle', stars: 5, text: 'Boils fast').save(failOnError: true)
            new Review(product: 'kettle', stars: 4, text: 'Nice and quiet').save(failOnError: true)
            new Review(product: 'lamp', stars: 2, text: 'Too dark').save(failOnError: true)
        }
    }
}
