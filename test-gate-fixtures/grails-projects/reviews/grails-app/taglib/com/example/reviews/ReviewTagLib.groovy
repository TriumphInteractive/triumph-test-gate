package com.example.reviews

class ReviewTagLib {

    static namespace = 'review'
    static defaultEncodeAs = [taglib: 'none']

    ReviewService reviewService

    /**
     * @attr count REQUIRED
     */
    def stars = { attrs ->
        out << '<span class="stars">' << ('*' * (attrs.count as int)) << '</span>'
    }

    /**
     * @attr product REQUIRED
     */
    def summary = { attrs ->
        out << render(template: '/review/summary', plugin: 'reviews', model: [
                average: reviewService.average(attrs.product), reviews: reviewService.of(attrs.product)])
    }
}
