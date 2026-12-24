package com.example.teashop

import groovy.json.JsonSlurper
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment
import org.springframework.boot.test.web.server.LocalServerPort
import spock.lang.Specification

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class LiveReportSpec extends Specification {

    @LocalServerPort
    int port

    def "names what is sold out"() {
        expect:
        new JsonSlurper().parse(new URL("http://localhost:$port/reports/stock")).soldOut == 'Dragon Well'
    }
}
