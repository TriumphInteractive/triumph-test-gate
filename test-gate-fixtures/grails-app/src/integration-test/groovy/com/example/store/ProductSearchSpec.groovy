package com.example.store

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class ProductSearchSpec extends Specification implements HttpClientSupport {

    void 'search renders only the rows'() {
        when:
        String body = http('/product/search?q=mug').body()

        then:
        body.contains('<li class="product">Blue mug')
        !body.contains('<html')
    }
}
