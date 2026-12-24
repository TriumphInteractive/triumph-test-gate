package com.triumphinteractive.testgate.spring.boot;

import java.util.List;

import org.springframework.test.context.ContextConfigurationAttributes;
import org.springframework.test.context.ContextCustomizer;
import org.springframework.test.context.ContextCustomizerFactory;
import org.springframework.test.context.ContextHierarchy;
import org.springframework.test.context.TestContextAnnotationUtils;

/** Notices contexts that load while no listener of ours has opened a window. */
public final class BootIsolationContextCustomizerFactory implements ContextCustomizerFactory {

    @Override
    public ContextCustomizer createContextCustomizer(Class<?> testClass,
            List<ContextConfigurationAttributes> configAttributes) {

        BootIsolation isolation = BootIsolation.current();
        if (!isolation.enabled()) {
            return null;
        }
        // For a hierarchy, this is the class that declares the level, which can be an abstract base class.
        if (TestContextAnnotationUtils.findAnnotationDescriptor(testClass, ContextHierarchy.class) == null) {
            isolation.contextTest(testClass);
        }
        return BootIsolationContextCustomizer.INSTANCE;
    }
}
