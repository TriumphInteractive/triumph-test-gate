package com.example.nursery

import spock.lang.Specification

class OpeningHoursSpec extends Specification {

    void 'opens at nine'() {
        expect:
        !new OpeningHours().open(8)
        new OpeningHours().open(9)
    }
}
