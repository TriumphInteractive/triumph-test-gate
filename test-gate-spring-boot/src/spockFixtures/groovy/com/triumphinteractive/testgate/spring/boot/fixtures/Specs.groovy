package com.triumphinteractive.testgate.spring.boot.fixtures

import com.triumphinteractive.testgate.spring.boot.fixtures.Events.One
import com.triumphinteractive.testgate.spring.boot.fixtures.Events.Part
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.annotation.DirtiesContext.ClassMode
import org.springframework.test.context.ContextConfiguration
import spock.lang.Specification

abstract class LoggingSpec extends Specification {

    @Autowired
    Part part

    void log(String event) {
        Events.add("${getClass().simpleName}.$event" as String)
    }

    def setupSpec() {
        log('setupSpec')
    }

    def setup() {
        assert part != null
        log('setup')
    }

    def cleanup() {
        log('cleanup')
    }

    def cleanupSpec() {
        log('cleanupSpec')
    }
}

@ContextConfiguration(classes = One)
class SharedSpec extends LoggingSpec {

    def "row #row"() {
        expect:
        log("row $row")

        where:
        row << [1, 2]
    }
}

@ContextConfiguration(classes = One)
class OtherSharedSpec extends LoggingSpec {

    def "feature"() {
        expect:
        log('feature')
    }
}

@ContextConfiguration(classes = One)
@DirtiesContext(classMode = ClassMode.AFTER_EACH_TEST_METHOD)
class DirtyRowsSpec extends LoggingSpec {

    def "row #row"() {
        expect:
        log("row $row")

        where:
        row << [1, 2]
    }
}

@ContextConfiguration(classes = One)
@DirtiesContext(classMode = ClassMode.BEFORE_EACH_TEST_METHOD)
class DirtyBeforeSpec extends LoggingSpec {

    def "feature"() {
        expect:
        log('feature')
    }
}

@ContextConfiguration(classes = One)
@DirtiesContext
class DirtyClassSpec extends LoggingSpec {

    def "feature"() {
        expect:
        log('feature')
    }
}
