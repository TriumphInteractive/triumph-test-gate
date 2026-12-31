package com.example.reviews

class ReviewController {

    ReviewService reviewService

    def index(String product) {
        [product: product, reviews: reviewService.of(product), note: reviewService.stamped('All reviews')]
    }

    def count(String product) {
        render(text: "${reviewService.of(product).size()} reviews")
    }
}
