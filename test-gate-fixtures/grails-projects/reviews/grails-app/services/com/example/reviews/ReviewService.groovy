package com.example.reviews

import grails.gorm.transactions.ReadOnly

@ReadOnly
class ReviewService {

    ReviewStamp reviewStamp

    List<Review> of(String product) {
        Review.findAllByProduct(product, [sort: 'stars', order: 'desc'])
    }

    BigDecimal average(String product) {
        List<Review> reviews = of(product)
        reviews ? (reviews*.stars.sum() / reviews.size()).setScale(1, java.math.RoundingMode.HALF_UP) : 0.0G
    }

    String stamped(String text) {
        reviewStamp.mark(text)
    }
}
