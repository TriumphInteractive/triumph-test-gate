package com.example.teashop.catalog

import spock.lang.Specification

class BrewingGuideSpec extends Specification {

    def "#kind tea: #instructions"() {
        expect:
        BrewingGuide.forKind(kind).instructions() == instructions

        where:
        kind    || instructions
        'green' || '2 min at 75 C'
        'Black' || '4 min at 95 C'
    }
}
