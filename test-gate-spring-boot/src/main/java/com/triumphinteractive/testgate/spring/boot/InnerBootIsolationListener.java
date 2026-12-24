package com.triumphinteractive.testgate.spring.boot;

import org.springframework.test.context.TestContext;
import org.springframework.test.context.event.ApplicationEventsTestExecutionListener;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;

/** Runs after the BEFORE modes of {@code @DirtiesContext} and before the listeners that load the context again. */
public final class InnerBootIsolationListener extends AbstractBootIsolationListener {

    public InnerBootIsolationListener() {
        super(ApplicationEventsTestExecutionListener.ORDER - 1);
    }

    @Override
    public void beforeTestClass(TestContext testContext) {
        BootIsolation isolation = BootIsolation.current();
        // Spring publishes an event to a cached context now, which can restart it. It does not load a missing one.
        if (isolation.enabled() && testContext.hasApplicationContext()) {
            isolation.enter(testContext);
        }
    }

    @Override
    public void prepareTestInstance(TestContext testContext) {
        BootIsolation isolation = BootIsolation.current();
        if (isolation.enabled()) {
            isolation.enter(testContext);
        }
    }

    @Override
    public void beforeTestMethod(TestContext testContext) {
        BootIsolation isolation = BootIsolation.current();
        // Only then does Spring inject again, which loads the context. Otherwise it may never be needed.
        if (isolation.enabled() && Boolean.TRUE.equals(
                testContext.getAttribute(DependencyInjectionTestExecutionListener.REINJECT_DEPENDENCIES_ATTRIBUTE))) {
            isolation.enter(testContext);
        }
    }
}
