package com.example.store

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class HomePageSpec extends Specification implements HttpClientSupport {

    void 'the home page contains the warmed shell, the panel, and the footer'() {
        when:
        def response = http('/')

        then:
        response.statusCode() == 200
        response.body().contains('Shell ready')
        response.body().contains('data-title="Corner Store"')
        response.body().contains('<h2>Welcome</h2>')
        response.body().contains('Welcome to the store')
        response.body().contains('Open every day')
    }
}
