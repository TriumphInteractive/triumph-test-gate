package com.triumphinteractive.testgate.spring.boot;

import org.springframework.core.Ordered;
import org.springframework.test.context.TestExecutionListener;

abstract class AbstractBootIsolationListener implements TestExecutionListener, Ordered {

    private final int order;

    AbstractBootIsolationListener(int order) {
        this.order = order;
    }

    @Override
    public final int getOrder() {
        return order;
    }
}
