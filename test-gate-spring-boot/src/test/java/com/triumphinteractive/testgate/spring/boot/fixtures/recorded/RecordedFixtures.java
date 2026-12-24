package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;

@SpringBootConfiguration(proxyBeanMethods = false)
class RecordedApp {

    @Bean(initMethod = "warmUp")
    Orders orders(Warmer warmer) {
        return new Orders();
    }

    @Bean
    Warmer warmer() {
        return new Warmer();
    }
}

/** Runs at boot only. */
class Warmer {

    Warmer() {
        load();
    }

    private void load() {
    }
}

/** Runs at boot, and other methods of it in the tests. */
class Orders {

    void warmUp() {
    }

    int calledByFirst() {
        return 1;
    }

    int calledBySecond() {
        return 2;
    }
}

@SpringBootTest(classes = RecordedApp.class)
class FirstRecorded {

    @Autowired
    Orders orders;

    @Test
    void test() {
        assertEquals(1, orders.calledByFirst());
    }
}

@SpringBootTest(classes = RecordedApp.class)
class SecondRecorded {

    @Autowired
    Orders orders;

    @Test
    void test() {
        assertEquals(2, orders.calledBySecond());
    }
}

@SpringBootTest(classes = RecordedApp.class, properties = "other=true")
class OtherContextRecorded {

    @Test
    void test() {
    }
}
