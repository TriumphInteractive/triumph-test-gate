package com.example.store

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class StatusApiSpec extends Specification implements HttpClientSupport {

    void 'the status is JSON'() {
        when:
        def response = http('/api/status')

        then:
        response.statusCode() == 200
        response.body().contains('"status":"UP"')
        response.body().contains('"products":3')
    }
}
