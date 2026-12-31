package com.example.shop

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class ReviewCountSpec extends Specification implements HttpClientSupport {

    void 'counts the reviews'() {
        expect:
        http('/review/count?product=lamp').body() == '1 reviews'
    }
}
