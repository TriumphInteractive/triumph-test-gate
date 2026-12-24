package com.example.teashop.catalog

import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import spock.lang.Specification

@SpringBootTest
@AutoConfigureMockMvc
class CatalogServiceSpec extends Specification {

    @Autowired
    CatalogService catalog

    def "hides teas that are sold out"() {
        expect:
        catalog.browse('green')*.name() == ['Gunpowder', 'Sencha']
    }

    def "still finds a sold out tea by its number"() {
        expect:
        catalog.get(4).name() == 'Dragon Well'
    }

    def "explains which tea is missing"() {
        when:
        catalog.get(77)

        then:
        def e = thrown(NoSuchElementException)
        e.message == 'No tea with number 77'
    }
}
