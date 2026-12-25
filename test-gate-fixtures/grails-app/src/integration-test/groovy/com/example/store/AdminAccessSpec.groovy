package com.example.store

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class AdminAccessSpec extends Specification implements HttpClientSupport {

    void 'the admin page needs the token'() {
        expect:
        http('/admin/index').statusCode() == 403
    }

    void 'the admin page lists sold out products'() {
        when:
        String body = http('/admin/index', 'X-Admin-Token': 'open-sesame').body()

        then:
        body.contains('Sold out')
        body.contains('<li>POT-1</li>')
    }

    void 'the admin page says who checked the token'() {
        expect:
        http('/admin/index', 'X-Admin-Token': 'open-sesame').headers().firstValue('X-Checked-By').get() == 'desk'
    }
}
