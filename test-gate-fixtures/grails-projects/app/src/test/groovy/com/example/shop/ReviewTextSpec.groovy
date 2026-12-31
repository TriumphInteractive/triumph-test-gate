package com.example.shop

import com.example.reviews.ReviewText
import spock.lang.Specification

class ReviewTextSpec extends Specification {

    void 'a long text is cut'() {
        expect:
        ReviewText.shorten('a text with more than twenty letters') == 'a text with more tha...'
    }
}
