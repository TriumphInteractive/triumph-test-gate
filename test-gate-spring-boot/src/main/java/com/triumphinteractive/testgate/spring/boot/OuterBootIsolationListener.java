package com.triumphinteractive.testgate.spring.boot;

import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.web.ServletTestExecutionListener;
import org.springframework.test.context.web.WebAppConfiguration;

/** Runs before all listeners of Spring that load a context, and after all listeners that close one. */
public final class OuterBootIsolationListener extends AbstractBootIsolationListener {

    /** Prefix of its attributes. The constants of the class itself are not usable without the servlet API. */
    private static final String SERVLET_LISTENER = "org.springframework.test.context.web.ServletTestExecutionListener";

    public OuterBootIsolationListener() {
        super(ServletTestExecutionListener.ORDER - 1);
    }

    @Override
    public void beforeTestClass(TestContext testContext) {
        BootIsolation isolation = BootIsolation.current();
        if (isolation.enabled()) {
            isolation.classStarted(testContext.getTestClass());
        }
    }

    @Override
    public void prepareTestInstance(TestContext testContext) {
        enterIfServletListenerIsNext(testContext);
    }

    @Override
    public void beforeTestMethod(TestContext testContext) {
        enterIfServletListenerIsNext(testContext);
    }

    @Override
    public void afterTestMethod(TestContext testContext) {
        BootIsolation isolation = BootIsolation.current();
        if (isolation.enabled()) {
            isolation.methodFinished(testContext);
        }
    }

    @Override
    public void afterTestClass(TestContext testContext) {
        BootIsolation isolation = BootIsolation.current();
        if (isolation.enabled()) {
            isolation.classFinished(testContext);
        }
    }

    /** Other tests use the context later: a listener in between may start something that the context needs. */
    private static void enterIfServletListenerIsNext(TestContext testContext) {
        BootIsolation isolation = BootIsolation.current();
        if (isolation.enabled()
                && !Boolean.TRUE.equals(testContext.getAttribute(SERVLET_LISTENER + ".populatedRequestContextHolder"))
                && (Boolean.TRUE.equals(testContext.getAttribute(SERVLET_LISTENER + ".activateListener"))
                || AnnotatedElementUtils.hasAnnotation(testContext.getTestClass(), WebAppConfiguration.class))) {
            isolation.enter(testContext);
        }
    }
}
