package sample;

import org.junit.platform.engine.EngineDiscoveryRequest;
import org.junit.platform.engine.ExecutionRequest;
import org.junit.platform.engine.TestDescriptor;
import org.junit.platform.engine.TestEngine;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.UniqueId;
import org.junit.platform.engine.support.descriptor.AbstractTestDescriptor;
import org.junit.platform.engine.support.descriptor.EngineDescriptor;
import org.junit.platform.engine.support.descriptor.MethodSource;

/** Reports two methods of one nested class, without a class level. */
final class MethodEngine implements TestEngine {

    static final class Holder {
        static void one() {
            InMethodEngine.hit();
        }

        static void two() {
            InMethodEngine.hit();
        }
    }

    @Override
    public String getId() {
        return "method-only";
    }

    @Override
    public TestDescriptor discover(EngineDiscoveryRequest request, UniqueId id) {
        EngineDescriptor engine = new EngineDescriptor(id, "Methods");
        for (String name : new String[] {"one", "two"}) {
            engine.addChild(new AbstractTestDescriptor(id.append("method", name), name,
                    MethodSource.from("sample.MethodEngine$Holder", name)) {
                @Override
                public Type getType() {
                    return Type.TEST;
                }
            });
        }
        return engine;
    }

    @Override
    public void execute(ExecutionRequest request) {
        var listener = request.getEngineExecutionListener();
        listener.executionStarted(request.getRootTestDescriptor());
        for (TestDescriptor test : request.getRootTestDescriptor().getChildren()) {
            listener.executionStarted(test);
            if (test.getDisplayName().equals("one")) {
                Holder.one();
            } else {
                Holder.two();
            }
            listener.executionFinished(test, TestExecutionResult.successful());
        }
        listener.executionFinished(request.getRootTestDescriptor(), TestExecutionResult.successful());
    }
}
