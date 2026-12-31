package com.example.reviews

import spock.lang.Specification

/** Runs with the plugin, not with the gate of the application. */
class ReviewTextSpec extends Specification {

    void 'a short text stays'() {
        expect:
        ReviewText.shorten('fine') == 'fine'
    }
}
