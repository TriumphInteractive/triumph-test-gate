package com.example.store

import grails.testing.web.taglib.TagLibUnitTest
import spock.lang.Specification

class PanelTagLibSpec extends Specification implements TagLibUnitTest<PanelTagLib> {

    void 'renders the shared template around the body'() {
        when:
        String html = applyTemplate('<g:panel title="News">Hello</g:panel>')

        then:
        html.contains('<h2>News</h2>')
        html.contains('Hello')
    }
}
