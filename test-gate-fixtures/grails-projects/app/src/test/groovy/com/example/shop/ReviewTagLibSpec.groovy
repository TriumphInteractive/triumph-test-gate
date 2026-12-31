package com.example.shop

import com.example.reviews.ReviewTagLib
import grails.testing.web.taglib.TagLibUnitTest
import spock.lang.Specification

class ReviewTagLibSpec extends Specification implements TagLibUnitTest<ReviewTagLib> {

    void 'shows a star for each point'() {
        expect:
        applyTemplate('<review:stars count="3"/>') == '<span class="stars">***</span>'
    }
}
