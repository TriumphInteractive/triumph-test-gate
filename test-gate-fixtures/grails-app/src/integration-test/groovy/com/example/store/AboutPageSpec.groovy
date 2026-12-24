package com.example.store

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class AboutPageSpec extends Specification implements HttpClientSupport {

    void 'a view that is mapped without a controller'() {
        expect:
        http('/about').body().contains('A synthetic store.')
    }

    void 'an unknown address'() {
        when:
        def response = http('/no/such/page/at/all')

        then:
        response.statusCode() == 404
        response.body().contains('Page not found')
    }
}
