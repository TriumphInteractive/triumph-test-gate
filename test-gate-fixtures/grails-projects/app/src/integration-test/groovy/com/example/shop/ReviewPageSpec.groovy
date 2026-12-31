package com.example.shop

import grails.testing.mixin.integration.Integration
import org.apache.grails.testing.http.client.HttpClientSupport
import spock.lang.Specification

@Integration
class ReviewPageSpec extends Specification implements HttpClientSupport {

    void 'lists the reviews with stars and a note'() {
        when:
        String body = http('/review/index?product=kettle').body()

        then:
        body.contains('All reviews [CHECKED]')
        body.contains('<li><span class="stars">*****</span> Boils fast</li>')
    }
}
