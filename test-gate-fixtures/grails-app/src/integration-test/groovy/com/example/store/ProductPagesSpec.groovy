package com.example.store

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class ProductPagesSpec extends Specification implements HttpClientSupport {

    void 'the list shows every product with its price'() {
        when:
        String body = http('/product/index').body()

        then:
        body.contains('All products')
        body.count('<li class="product">') == 3
        body.contains('$9.00')
    }

    void 'the details page'() {
        when:
        String body = http('/products/POT-1').body()

        then:
        body.contains('<title>Tea pot</title>')
        body.contains('<dd id="sku">POT-1</dd>')
        body.contains('$25.00')
        body.contains('sold out')
    }
}
