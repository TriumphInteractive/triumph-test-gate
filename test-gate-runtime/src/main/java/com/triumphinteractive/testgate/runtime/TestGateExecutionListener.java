package com.triumphinteractive.testgate.runtime;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.TestSource;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.ClassSource;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Reports the start and end of top-level test classes. The outermost identifier with a class decides; everything below
 * it (nested classes, class templates, methods, invocations, dynamic tests) belongs to that class, whatever its own
 * source is. An engine that has no class level gets one start and end for each method.
 */
public final class TestGateExecutionListener implements TestExecutionListener {

    private static final String SUITE_ENGINE = "junit-platform-suite";

    private final TestGateRecorder recorder = TestGateRecorder.current();
    private final Map<UniqueId, Owner> running = new ConcurrentHashMap<>();

    private record Owner(String testClass, boolean outermost) {
    }

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        recorder.planStarted();
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
        recorder.planFinished();
    }

    @Override
    public void executionStarted(TestIdentifier identifier) {
        if (recorder.enabled()) {
            guard(() -> start(identifier));
        }
    }

    @Override
    public void executionFinished(TestIdentifier identifier, TestExecutionResult result) {
        if (recorder.enabled()) {
            guard(() -> finish(identifier));
        }
    }

    @Override
    public void executionSkipped(TestIdentifier identifier, String reason) {
        // The condition that skipped the class may have run project code.
        if (recorder.enabled()) {
            guard(() -> {
                if (identifier.isTest() || testClass(identifier) != null) {
                    start(identifier);
                    finish(identifier);
                }
            });
        }
    }

    private void start(TestIdentifier identifier) {
        Owner parent = identifier.getParentIdObject().map(running::get).orElse(null);
        if (parent != null) {
            running.put(identifier.getUniqueIdObject(), new Owner(parent.testClass, false));
            return;
        }
        String testClass = testClass(identifier);
        if (testClass != null) {
            running.put(identifier.getUniqueIdObject(), new Owner(testClass, true));
            recorder.testStarted(testClass);
        } else if (identifier.isTest()) {
            recorder.uncertain("No test class is known for " + identifier.getUniqueId());
        }
    }

    private void finish(TestIdentifier identifier) {
        Owner owner = running.remove(identifier.getUniqueIdObject());
        if (owner != null && owner.outermost) {
            recorder.testFinished(owner.testClass);
        }
    }

    private void guard(Runnable action) {
        try {
            action.run();
        } catch (Throwable e) {
            recorder.uncertain("Internal error in the listener: " + Failures.text(e));
        }
    }

    private String testClass(TestIdentifier identifier) {
        List<UniqueId.Segment> segments = identifier.getUniqueIdObject().getSegments();
        for (int i = segments.size() - 1; i >= 0; i--) {
            if (segments.get(i).getType().equals("engine")) {
                // A suite class only lists test classes, it is none itself.
                if (segments.get(i).getValue().equals(SUITE_ENGINE)) {
                    return null;
                }
                break;
            }
        }
        TestSource source = identifier.getSource().orElse(null);
        if (source instanceof ClassSource classSource) {
            return topLevel(classSource.getClassName(), classSource::getJavaClass);
        }
        if (source instanceof MethodSource methodSource) {
            return topLevel(methodSource.getClassName(), methodSource::getJavaClass);
        }
        return null;
    }

    private String topLevel(String name, Supplier<Class<?>> loader) {
        if (name.indexOf('$') < 0) {
            return name;
        }
        try {
            Class<?> type = loader.get();
            while (type.getEnclosingClass() != null) {
                type = type.getEnclosingClass();
            }
            return type.getName();
        } catch (RuntimeException | LinkageError e) {
            recorder.uncertain("The top-level class of " + name + " is not known: " + Failures.text(e));
            return name;
        }
    }
}
