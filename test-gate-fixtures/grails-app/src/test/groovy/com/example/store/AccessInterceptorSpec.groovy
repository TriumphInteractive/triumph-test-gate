package com.example.store

import grails.testing.web.interceptor.InterceptorUnitTest
import spock.lang.Specification

class AccessInterceptorSpec extends Specification implements InterceptorUnitTest<AccessInterceptor> {

    void 'guards only the admin controller'() {
        when:
        withRequest(controller: controllerName)

        then:
        interceptor.doesMatch() == matches

        where:
        controllerName || matches
        'admin'        || true
        'product'      || false
    }
}
