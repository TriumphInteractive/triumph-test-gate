package com.example.shop

import com.example.reviews.ReviewService
import grails.testing.mixin.integration.Integration
import spock.lang.Specification

@Integration
class ReviewServiceSpec extends Specification {

    ReviewService reviewService

    void 'the best review comes first'() {
        expect:
        reviewService.of('kettle')*.stars == [5, 4]
        reviewService.of('kettle').first().praise
    }
}
