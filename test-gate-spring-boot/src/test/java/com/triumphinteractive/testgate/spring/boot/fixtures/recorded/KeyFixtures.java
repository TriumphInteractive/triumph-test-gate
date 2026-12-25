package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import java.util.List;

import org.junit.jupiter.api.Test;

import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactories;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

/** Entered when the recorder calls a method of an object of the project. */
final class Asked {

    private Asked() {
    }

    static void byTheRecorder() {
    }
}

/**
 * A part of the key of the context cache, as a project may write it. Spring compares the keys; that is its business, and
 * a project may do there what it likes.
 */
final class WatchingCustomizer implements ContextCustomizer {

    @Override
    public void customizeContext(ConfigurableApplicationContext context, MergedContextConfiguration configuration) {
    }

    @Override
    public boolean equals(Object other) {
        watch();
        return other instanceof WatchingCustomizer;
    }

    @Override
    public int hashCode() {
        watch();
        return 1;
    }

    @Override
    public String toString() {
        watch();
        return "watching";
    }

    private static void watch() {
        boolean recorder = StackWalker.getInstance().walk(frames -> frames.anyMatch(
                frame -> frame.getClassName().startsWith("com.triumphinteractive.testgate.runtime.")));
        if (recorder) {
            Asked.byTheRecorder();
        }
    }
}

final class WatchingFactory implements ContextCustomizerFactory {

    @Override
    public ContextCustomizer createContextCustomizer(Class<?> testClass,
            List<ContextConfigurationAttributes> attributes) {
        return new WatchingCustomizer();
    }
}

@Configuration(proxyBeanMethods = false)
class WatchedConfiguration {

    @Bean
    String watched() {
        return "watched";
    }
}

@SpringJUnitConfig(WatchedConfiguration.class)
@ContextCustomizerFactories(WatchingFactory.class)
class WatchedFirstRecorded {

    @Test
    void test() {
    }
}

@SpringJUnitConfig(WatchedConfiguration.class)
@ContextCustomizerFactories(WatchingFactory.class)
class WatchedSecondRecorded {

    @Test
    void test() {
    }
}
