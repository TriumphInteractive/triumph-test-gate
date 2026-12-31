package com.example.shop

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class StartPageSpec extends Specification implements HttpClientSupport {

    void 'greets'() {
        expect:
        http('/').body().contains('<h1>Good morning</h1>')
    }
}
