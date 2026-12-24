package com.triumphinteractive.testgate.spring.boot;

import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.MergedContextConfiguration;

/** Customizers are part of the cache key. One constant for all contexts keeps equal configurations equal. */
enum BootIsolationContextCustomizer implements ContextCustomizer {
    INSTANCE;

    @Override
    public void customizeContext(ConfigurableApplicationContext context, MergedContextConfiguration configuration) {
        BootIsolation isolation = BootIsolation.current();
        if (isolation.enabled()) {
            isolation.contextCreated(context, configuration);
        }
    }
}
