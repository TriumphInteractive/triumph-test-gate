package com.example.shop

import com.example.reviews.StrictStarScale
import grails.testing.services.ServiceUnitTest
import spock.lang.Specification

class PriceServiceSpec extends Specification implements ServiceUnitTest<PriceService> {

    void 'good products cost one more'() {
        given:
        service.scale = new StrictStarScale()

        expect:
        service.rated('kettle', 5) == 31
        service.rated('kettle', 4) == 30
    }
}
