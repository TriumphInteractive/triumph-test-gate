package com.triumphinteractive.testgate.spring.boot.fixtures;


import com.triumphinteractive.testgate.spring.boot.fixtures.Events.Broken;
import com.triumphinteractive.testgate.spring.boot.fixtures.Events.Each;
import com.triumphinteractive.testgate.spring.boot.fixtures.Events.Inner;
import com.triumphinteractive.testgate.spring.boot.fixtures.Events.Late;
import com.triumphinteractive.testgate.spring.boot.fixtures.Events.NeedsResource;
import com.triumphinteractive.testgate.spring.boot.fixtures.Events.Nesting;
import com.triumphinteractive.testgate.spring.boot.fixtures.Events.One;
import com.triumphinteractive.testgate.spring.boot.fixtures.Events.Part;
import com.triumphinteractive.testgate.spring.boot.fixtures.Events.Plain;
import com.triumphinteractive.testgate.spring.boot.fixtures.Events.Three;
import com.triumphinteractive.testgate.spring.boot.fixtures.Events.Two;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.annotation.DirtiesContext.ClassMode;
import org.springframework.test.annotation.DirtiesContext.HierarchyMode;
import org.springframework.test.annotation.DirtiesContext.MethodMode;
import org.springframework.test.context.BootstrapWith;
import org.springframework.test.context.CacheAwareContextLoaderDelegate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.ContextCustomizerFactories;
import org.springframework.test.context.ContextHierarchy;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.TestExecutionListener;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.cache.DefaultCacheAwareContextLoaderDelegate;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.support.DefaultTestContextBootstrapper;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;
import org.springframework.test.context.web.WebAppConfiguration;

// Launched by name from the tests of the package above; Gradle does not run them on its own.

final class Named {

    private Named() {
    }

    static void body(Object test, String method) {
        Events.add(test.getClass().getSimpleName() + "." + method);
    }
}

@SpringJUnitConfig(One.class)
class First {

    @BeforeAll
    static void beforeAll() {
        Events.add("First.beforeAll");
    }

    @AfterAll
    static void afterAll() {
        Events.add("First.afterAll");
    }

    @BeforeEach
    void beforeEach() {
        Named.body(this, "beforeEach");
    }

    @AfterEach
    void afterEach() {
        Named.body(this, "afterEach");
    }

    @Test
    void a() {
        Named.body(this, "a");
    }

    @Test
    void b() {
        Named.body(this, "b");
    }
}

@SpringJUnitConfig(One.class)
class UsesOne {
    @Test
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(Two.class)
class UsesTwo {
    @Test
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(Three.class)
class UsesThree {
    @Test
    void a() {
        Named.body(this, "a");
    }
}

@TestInstance(TestInstance.Lifecycle.PER_METHOD)
class NotSpring {
    @Test
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(One.class)
@DirtiesContext(classMode = ClassMode.BEFORE_CLASS)
class BeforeClassDirty {
    @Test
    void a() {
        Named.body(this, "a");
    }

    @AfterEach
    void afterEach() {
        Named.body(this, "afterEach");
    }

    @AfterAll
    static void afterAll() {
        Events.add("afterAll");
    }
}

@SpringJUnitConfig(One.class)
@DirtiesContext(classMode = ClassMode.AFTER_CLASS)
class AfterClassDirty {
    @Test
    void a() {
        Named.body(this, "a");
    }

    @AfterEach
    void afterEach() {
        Named.body(this, "afterEach");
    }

    @AfterAll
    static void afterAll() {
        Events.add("afterAll");
    }
}

@SpringJUnitConfig(One.class)
@DirtiesContext(classMode = ClassMode.BEFORE_EACH_TEST_METHOD)
class BeforeEachDirty {
    @Test
    void a() {
        Named.body(this, "a");
    }

    @Test
    void b() {
        Named.body(this, "b");
    }

    @AfterEach
    void afterEach() {
        Named.body(this, "afterEach");
    }

    @AfterAll
    static void afterAll() {
        Events.add("afterAll");
    }
}

@SpringJUnitConfig(One.class)
@DirtiesContext(classMode = ClassMode.AFTER_EACH_TEST_METHOD)
class AfterEachDirty {
    @Test
    void a() {
        Named.body(this, "a");
    }

    @Test
    void b() {
        Named.body(this, "b");
    }

    @AfterEach
    void afterEach() {
        Named.body(this, "afterEach");
    }

    @AfterAll
    static void afterAll() {
        Events.add("afterAll");
    }
}

@SpringJUnitConfig(One.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DirtiesContext(classMode = ClassMode.AFTER_EACH_TEST_METHOD)
class AfterEachDirtyPerClass {
    @Test
    void a() {
        Named.body(this, "a");
    }

    @Test
    void b() {
        Named.body(this, "b");
    }

    @AfterEach
    void afterEach() {
        Named.body(this, "afterEach");
    }

    @AfterAll
    static void afterAll() {
        Events.add("afterAll");
    }
}

@SpringJUnitConfig(One.class)
class BeforeMethodDirty {
    @Test
    void a() {
        Named.body(this, "a");
    }

    @Test
    @DirtiesContext(methodMode = MethodMode.BEFORE_METHOD)
    void b() {
        Named.body(this, "b");
    }

    @AfterEach
    void afterEach() {
        Named.body(this, "afterEach");
    }

    @AfterAll
    static void afterAll() {
        Events.add("afterAll");
    }
}

@SpringJUnitConfig(One.class)
class AfterMethodDirty {
    @Test
    @DirtiesContext(methodMode = MethodMode.AFTER_METHOD)
    void a() {
        Named.body(this, "a");
    }

    @Test
    void b() {
        Named.body(this, "b");
    }

    @AfterEach
    void afterEach() {
        Named.body(this, "afterEach");
    }

    @AfterAll
    static void afterAll() {
        Events.add("afterAll");
    }
}

@ExtendWith(SpringExtension.class)
@ContextHierarchy({
        @ContextConfiguration(name = "parent", classes = One.class),
        @ContextConfiguration(name = "child", classes = Two.class)})
class Child {
    @Test
    void a() {
        Named.body(this, "a");
    }
}

@ExtendWith(SpringExtension.class)
@ContextHierarchy({
        @ContextConfiguration(name = "parent", classes = One.class),
        @ContextConfiguration(name = "child", classes = Three.class)})
class Sibling {
    @Test
    void a() {
        Named.body(this, "a");
    }
}

@ExtendWith(SpringExtension.class)
@ContextHierarchy({
        @ContextConfiguration(name = "parent", classes = One.class),
        @ContextConfiguration(name = "child", classes = Two.class)})
class ChildDirtyExhaustive {
    @Test
    @DirtiesContext(hierarchyMode = HierarchyMode.EXHAUSTIVE)
    void a() {
        Named.body(this, "a");
    }
}

@ExtendWith(SpringExtension.class)
@ContextHierarchy({
        @ContextConfiguration(name = "parent", classes = One.class),
        @ContextConfiguration(name = "child", classes = Two.class)})
class ChildDirtyCurrentLevel {
    @Test
    @DirtiesContext(hierarchyMode = HierarchyMode.CURRENT_LEVEL)
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(Broken.class)
class StartFails {
    @Test
    void a() {
        Named.body(this, "a");
    }

    @Test
    void b() {
        Named.body(this, "b");
    }
}

@SpringJUnitConfig(One.class)
class ConstructorInjected {
    ConstructorInjected(@Autowired Part part) {
        Events.add("ConstructorInjected.<init>");
    }

    @BeforeAll
    static void beforeAll() {
        Events.add("ConstructorInjected.beforeAll");
    }

    @Test
    void a() {
        Named.body(this, "a");
    }

    @Test
    void b() {
        Named.body(this, "b");
    }
}

@SpringJUnitConfig(One.class)
@DirtiesContext(classMode = ClassMode.AFTER_EACH_TEST_METHOD)
class ConstructorInjectedDirty {
    ConstructorInjectedDirty(@Autowired Part part) {
        Events.add("ConstructorInjectedDirty.<init>");
    }

    @Test
    void a() {
        Named.body(this, "a");
    }

    @Test
    void b() {
        Named.body(this, "b");
    }

    @AfterEach
    void afterEach() {
        Named.body(this, "afterEach");
    }

    @AfterAll
    static void afterAll() {
        Events.add("afterAll");
    }
}

@SpringJUnitConfig(One.class)
class BeforeAllInjected {
    @BeforeAll
    static void beforeAll(@Autowired Part part) {
        Events.add("BeforeAllInjected.beforeAll");
    }

    @Test
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(One.class)
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class OwnListeners {
    @Test
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(One.class)
class Outer {
    @Test
    void a() {
        Named.body(this, "a");
    }

    @Nested
    @SpringJUnitConfig(Two.class)
    class Other {
        @Test
        void a() {
            Named.body(this, "a");
        }
    }

    @Nested
    class Same {
        @Test
        void a() {
            Named.body(this, "a");
        }
    }
}


class InheritedOuter extends Outer {

}

@ExtendWith({SpringExtension.class, ResourceUser.Starter.class})
@ContextConfiguration(classes = NeedsResource.class)
class ResourceUser {
    static final class Starter implements BeforeAllCallback {
        @Override
        public void beforeAll(ExtensionContext context) {
            Events.add("start resource");
            NeedsResource.resourceUp = true;
        }
    }

    @Test
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(NeedsResource.class)
@TestExecutionListeners(listeners = ResourceListenerUser.Starter.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class ResourceListenerUser {
    static final class Starter implements TestExecutionListener, org.springframework.core.Ordered {
        @Override
        public int getOrder() {
            return 1200;
        }

        @Override
        public void prepareTestInstance(TestContext testContext) {
            Events.add("start resource");
            NeedsResource.resourceUp = true;
        }
    }

    @Test
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(One.class)
@WebAppConfiguration("src/test")
class Web {
    @Test
    void a() {
        Named.body(this, "a");
    }

    @Test
    void b() {
        Named.body(this, "b");
    }
}

@SpringJUnitConfig(One.class)
@WebAppConfiguration("src/test")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DirtiesContext(classMode = ClassMode.AFTER_EACH_TEST_METHOD)
class WebDirtyPerClass {
    @Test
    void a() {
        Named.body(this, "a");
    }

    @Test
    void b() {
        Named.body(this, "b");
    }
}

@SpringJUnitConfig(Late.class)
class LateUser {
    @Autowired
    Plain late;

    @Test
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(Late.class)
class LateUserAgain {
    @Autowired
    Plain late;

    @Test
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(Each.class)
class EachUser {
    @Autowired
    Plain each;

    @Test
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(Nesting.class)
class NestingUser {
    @Autowired
    Inner inner;

    @Test
    void a() {
        inner.deep();
        Named.body(this, "a");
    }
}

@SpringJUnitConfig
class NothingConfigured {
    @Test
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(Three.class)
@ContextCustomizerFactories(factories = {}, mergeMode = ContextCustomizerFactories.MergeMode.REPLACE_DEFAULTS)
class NoCustomizers {
    @Test
    void a() {
        Named.body(this, "a");
    }
}

@TestInstance(TestInstance.Lifecycle.PER_METHOD)
class Programmatic {
    @Autowired
    ApplicationContext context;

    @Test
    void a() throws Exception {
        Events.add("Programmatic.before");
        new TestContextManager(UsesOne.class).prepareTestInstance(new UsesOne());
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(One.class)
@Execution(ExecutionMode.CONCURRENT)
class ParallelMethods {
    @Test
    void a() {
    }

    @Test
    void b() {
    }

    @Test
    void c() {
    }

    @Test
    void d() {
    }
}

@SpringJUnitConfig(NeedsResource.class)
@TestExecutionListeners(listeners = LaterListenerUser.Starter.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
class LaterListenerUser {
    static final class Starter implements TestExecutionListener, org.springframework.core.Ordered {
        @Override
        public int getOrder() {
            return 1900;
        }

        @Override
        public void prepareTestInstance(TestContext testContext) {
            Events.add("start resource");
            NeedsResource.resourceUp = true;
        }
    }

    @Test
    void a() {
        Named.body(this, "a");
    }
}

/** A delegate that other code in a project may well have: it only adds something to the default one. */
class CountingDelegate extends DefaultCacheAwareContextLoaderDelegate {

    @Override
    public ApplicationContext loadContext(MergedContextConfiguration configuration) {
        Events.add("own load");
        return super.loadContext(configuration);
    }

    static final class Bootstrapper extends DefaultTestContextBootstrapper {
        @Override
        protected CacheAwareContextLoaderDelegate getCacheAwareContextLoaderDelegate() {
            return new CountingDelegate();
        }
    }
}

/** A delegate that shares no code with the default one. */
class WrappingDelegate implements CacheAwareContextLoaderDelegate {

    private final CacheAwareContextLoaderDelegate wrapped = new DefaultCacheAwareContextLoaderDelegate();

    @Override
    public boolean isContextLoaded(MergedContextConfiguration configuration) {
        return wrapped.isContextLoaded(configuration);
    }

    @Override
    public ApplicationContext loadContext(MergedContextConfiguration configuration) {
        return wrapped.loadContext(configuration);
    }

    @Override
    public void closeContext(MergedContextConfiguration configuration, HierarchyMode mode) {
        wrapped.closeContext(configuration, mode);
    }

    static final class Bootstrapper extends DefaultTestContextBootstrapper {
        @Override
        protected CacheAwareContextLoaderDelegate getCacheAwareContextLoaderDelegate() {
            return new WrappingDelegate();
        }
    }
}

@SpringJUnitConfig(One.class)
@BootstrapWith(CountingDelegate.Bootstrapper.class)
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class SubclassedDelegate {
    @Test
    void a() {
        Named.body(this, "a");
    }
}

@SpringJUnitConfig(One.class)
@BootstrapWith(WrappingDelegate.Bootstrapper.class)
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class WrappedDelegate {
    @Test
    void a() {
        Named.body(this, "a");
    }
}
