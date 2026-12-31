package com.example.shop

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class ProductPageSpec extends Specification implements HttpClientSupport {

    void 'shows the summary of the plugin'() {
        when:
        String body = http('/products/kettle').body()

        then:
        body.contains('<p class="price">30</p>')
        body.contains('Average 4.5 of 2 reviews')
    }
}
