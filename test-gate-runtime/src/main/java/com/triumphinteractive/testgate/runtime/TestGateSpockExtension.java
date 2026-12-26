package com.triumphinteractive.testgate.runtime;

import org.spockframework.runtime.extension.IGlobalExtension;
import org.spockframework.runtime.model.SpecInfo;

/**
 * Spock runs the initializers of {@code @Shared} fields before it reports the start of the specification. Without this
 * extension, those of the first specification in a JVM would belong to the boot set. In a suite of the JUnit Platform
 * they belong to the suite. Everything else comes from {@link TestGateExecutionListener}.
 */
public final class TestGateSpockExtension implements IGlobalExtension {

    @Override
    public void visitSpec(SpecInfo spec) {
        TestGateRecorder recorder = TestGateRecorder.current();
        if (!recorder.enabled()) {
            return;
        }
        Class<?> topLevel = spec.getBottomSpec().getReflection();
        while (topLevel.getEnclosingClass() != null) {
            topLevel = topLevel.getEnclosingClass();
        }
        String testClass = topLevel.getName();
        for (SpecInfo part : spec.getSpecsBottomToTop()) {
            part.addSharedInitializerInterceptor(invocation -> {
                String owner = recorder.initializerStarted(testClass);
                try {
                    invocation.proceed();
                } finally {
                    recorder.testFinished(owner);
                }
            });
        }
    }
}
