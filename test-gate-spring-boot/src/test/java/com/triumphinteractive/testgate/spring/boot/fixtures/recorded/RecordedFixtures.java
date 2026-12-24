package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ContextCustomizerFactories;
import org.springframework.test.context.ContextHierarchy;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;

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

/** Loads the context in its constructor, and has none of the default customizers. */
@SpringBootTest(classes = RecordedApp.class)
@ContextCustomizerFactories(factories = {}, mergeMode = ContextCustomizerFactories.MergeMode.REPLACE_DEFAULTS)
class EarlyLoad {

    @Autowired
    EarlyLoad(Orders orders) {
        assertEquals(1, orders.calledByFirst());
    }

    @Test
    void test() {
    }
}

@SpringBootTest(classes = RecordedApp.class)
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class CustomLoad {

    @Autowired
    Orders orders;

    @Test
    void test() {
        assertEquals(2, orders.calledBySecond());
    }
}

class Empty {
}

@ExtendWith(SpringExtension.class)
@ContextHierarchy({@ContextConfiguration(classes = RecordedApp.class), @ContextConfiguration(classes = Empty.class)})
class Primed {

    @Test
    void test() {
    }
}

@ExtendWith(SpringExtension.class)
@ContextHierarchy({@ContextConfiguration(classes = RecordedApp.class), @ContextConfiguration(classes = Empty.class)})
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class Hierarchy {

    @Autowired
    Orders orders;

    @Test
    void test() {
        assertEquals(1, orders.calledByFirst());
    }
}

/** Has code that only runs when the context closes. */
class Connection {

    void open() {
    }

    void close() {
    }
}

@Configuration(proxyBeanMethods = false)
class ConnectionConfiguration {

    @Bean(initMethod = "open", destroyMethod = "close")
    Connection connection() {
        return new Connection();
    }
}

@SpringJUnitConfig(ConnectionConfiguration.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class DirtyRecorded {

    @Test
    void one() {
    }

    @Test
    void two() {
    }
}

@Configuration(proxyBeanMethods = false)
class FailingConfiguration {

    @Bean
    Object failing() {
        throw new IllegalStateException("on purpose");
    }
}

/** Passes although a context does not start. */
class FailedBootRecorded {

    @ContextConfiguration(classes = FailingConfiguration.class)
    static class Holder {
    }

    @Test
    void test() {
        assertThrows(IllegalStateException.class,
                () -> new TestContextManager(Holder.class).getTestContext().getApplicationContext());
        new Connection().open();
    }
}
