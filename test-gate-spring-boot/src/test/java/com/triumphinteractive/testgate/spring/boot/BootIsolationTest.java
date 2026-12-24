package com.triumphinteractive.testgate.spring.boot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.springframework.context.ApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.SpringVersion;
import org.springframework.test.context.MergedContextConfiguration;
import org.springframework.test.context.cache.DefaultCacheAwareContextLoaderDelegate;
import org.springframework.test.context.cache.DefaultContextCache;
import org.springframework.test.context.support.DefaultTestContext;

/** Every scenario also proves, in {@link SpringRun#run}, that recording changes neither contexts nor tests. */
class BootIsolationTest {

    private final SpringRun spring = new SpringRun();

    private void expect(String expected, String... classes) {
        assertEquals(expected.strip().replaceAll("\\s*\\|\\s*|\\s*\\n\\s*", "\n"), String.join("\n", spring.run(classes)));
    }

    @Test
    void runsOnTheExpectedSpringLine() {
        assertEquals(System.getProperty("testgate.expected.spring"), SpringVersion.getVersion());
    }

    @Test
    void sharedContextBootsOnceAndHitsHaveNoWindow() {
        expect("""
                [ First | context test First | First.beforeAll | -> context-1 | create 1 | <- context-1
                First.beforeEach | First.a | First.afterEach | First.beforeEach | First.b | First.afterEach
                First.afterAll | ] First
                [ UsesOne | context test UsesOne | UsesOne.a | ] UsesOne
                [ NotSpring | NotSpring.a | ] NotSpring
                """, "First", "UsesOne", "NotSpring");
        assertEquals(new ContextCacheMirror.Statistics(1, 0, 0, 0, 0), spring.statistics());
    }

    @Test
    void evictedContextIsAMissAgain() {
        spring.maxSize(2);
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | <- context-1 | UsesOne.a | ] UsesOne
                [ UsesTwo | context test UsesTwo | -> context-2 | create 2 | <- context-2 | UsesTwo.a | ] UsesTwo
                [ BeforeMethodDirty | context test BeforeMethodDirty | BeforeMethodDirty.a | BeforeMethodDirty.afterEach
                destroy 1 | -> context-1 | create 1 | <- context-1
                BeforeMethodDirty.b | BeforeMethodDirty.afterEach | afterAll | ] BeforeMethodDirty
                [ UsesThree | context test UsesThree | -> context-3 | destroy 2 | create 3 | <- context-3 | UsesThree.a
                ] UsesThree
                [ AfterClassDirty | context test AfterClassDirty | AfterClassDirty.a | AfterClassDirty.afterEach | afterAll
                destroy 1 | ] AfterClassDirty
                """, "UsesOne", "UsesTwo", "BeforeMethodDirty", "UsesThree", "AfterClassDirty");
        assertEquals(new ContextCacheMirror.Statistics(4, 1, 1, 0, 0), spring.statistics());
    }

    @Test
    void returningToAnEvictedContextIsAReboot() {
        spring.maxSize(1);
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | <- context-1 | UsesOne.a | ] UsesOne
                [ UsesTwo | context test UsesTwo | -> context-2 | destroy 1 | create 2 | <- context-2 | UsesTwo.a | ] UsesTwo
                [ AfterClassDirty | context test AfterClassDirty | -> context-1 | destroy 2 | create 1 | <- context-1
                AfterClassDirty.a | AfterClassDirty.afterEach | afterAll | destroy 1 | ] AfterClassDirty
                """, "UsesOne", "UsesTwo", "AfterClassDirty");
        assertEquals(new ContextCacheMirror.Statistics(3, 1, 2, 0, 0), spring.statistics());
    }

    @Test
    void dirtyBeforeClass() {
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | <- context-1 | UsesOne.a | ] UsesOne
                [ BeforeClassDirty | context test BeforeClassDirty | destroy 1 | -> context-1 | create 1 | <- context-1
                BeforeClassDirty.a | BeforeClassDirty.afterEach | afterAll | ] BeforeClassDirty
                """, "UsesOne", "BeforeClassDirty");
    }

    @Test
    void dirtyAfterClass() {
        expect("""
                [ AfterClassDirty | context test AfterClassDirty | -> context-1 | create 1 | <- context-1
                AfterClassDirty.a | AfterClassDirty.afterEach | afterAll | destroy 1 | ] AfterClassDirty
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | <- context-1 | UsesOne.a | ] UsesOne
                """, "AfterClassDirty", "UsesOne");
    }

    @Test
    void dirtyBeforeEachTestMethod() {
        expect("""
                [ BeforeEachDirty | context test BeforeEachDirty | -> context-1 | create 1 | <- context-1
                destroy 1 | -> context-1 | create 1 | <- context-1 | BeforeEachDirty.a | BeforeEachDirty.afterEach
                destroy 1 | -> context-1 | create 1 | <- context-1 | BeforeEachDirty.b | BeforeEachDirty.afterEach
                afterAll | ] BeforeEachDirty
                """, "BeforeEachDirty");
    }

    @ParameterizedTest
    @CsvSource({"AfterEachDirty", "AfterEachDirtyPerClass"})
    void dirtyAfterEachTestMethodRebootsOnTheNextOneAndKeepsTeardownWithTheTest(String name) {
        expect("""
                [ NAME | context test NAME | -> context-1 | create 1 | <- context-1 | NAME.a | NAME.afterEach | destroy 1
                -> context-1 | create 1 | <- context-1 | NAME.b | NAME.afterEach | destroy 1 | afterAll | ] NAME
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | <- context-1 | UsesOne.a | ] UsesOne
                """.replace("NAME", name), name, "UsesOne");
        assertEquals(new ContextCacheMirror.Statistics(3, 2, 0, 0, 0), spring.statistics());
    }

    @ParameterizedTest
    @CsvSource({"BeforeMethodDirty", "AfterMethodDirty"})
    void dirtyMethod(String name) {
        expect("""
                [ NAME | context test NAME | -> context-1 | create 1 | <- context-1 | NAME.a | NAME.afterEach | destroy 1
                -> context-1 | create 1 | <- context-1 | NAME.b | NAME.afterEach | afterAll | ] NAME
                """.replace("NAME", name), name);
    }

    @Test
    void hierarchyBootsParentInTheWindowOfTheChildAndSharesIt() {
        expect("""
                [ Child | context test Child | -> context-1 | create 1 | create 2 | <- context-1 | Child.a | ] Child
                [ Sibling | context test Sibling | -> context-3 | create 3 | <- context-3 | Sibling.a | ] Sibling
                """, "Child", "Sibling");
    }

    @Test
    void exhaustiveModeClosesTheParentToo() {
        expect("""
                [ Child | context test Child | -> context-1 | create 1 | create 2 | <- context-1 | Child.a | ] Child
                [ ChildDirtyExhaustive | context test ChildDirtyExhaustive | ChildDirtyExhaustive.a | destroy 2 | destroy 1
                ] ChildDirtyExhaustive
                [ Sibling | context test Sibling | -> context-3 | create 1 | create 3 | <- context-3 | Sibling.a | ] Sibling
                """, "Child", "ChildDirtyExhaustive", "Sibling");
    }

    @Test
    void currentLevelModeKeepsTheParent() {
        expect("""
                [ Child | context test Child | -> context-1 | create 1 | create 2 | <- context-1 | Child.a | ] Child
                [ ChildDirtyCurrentLevel | context test ChildDirtyCurrentLevel | ChildDirtyCurrentLevel.a | destroy 2
                ] ChildDirtyCurrentLevel
                [ Sibling | context test Sibling | -> context-3 | create 3 | <- context-3 | Sibling.a | ] Sibling
                """, "Child", "ChildDirtyCurrentLevel", "Sibling");
    }

    @Test
    void failedStartIsAWindowUpToTheThresholdAndMakesTheNextHitSuspicious() {
        spring.spring("spring.test.context.failure.threshold", "2");
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | <- context-1 | UsesOne.a | ] UsesOne
                [ StartFails | context test StartFails
                -> context-2 | create broken | <- context-2 | failed a()
                -> context-2 | create broken | <- context-2 | failed b() | ] StartFails
                [ AfterClassDirty | context test AfterClassDirty | -> context-1 | <- context-1 | AfterClassDirty.a
                AfterClassDirty.afterEach | afterAll | destroy 1 | ] AfterClassDirty
                """, "UsesOne", "StartFails", "AfterClassDirty");
    }

    @Test
    void attemptAboveTheFailureThresholdBootsNothing() {
        expect("""
                [ StartFails | context test StartFails | -> context-1 | create broken | <- context-1 | failed a()
                -> context-1 | <- context-1 | failed b() | ] StartFails
                """, "StartFails");
    }

    @Test
    void contextSwitchPausesAndRestartsInTheWindow() {
        spring.pausing("on_context_switch");
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | start 1 | <- context-1 | UsesOne.a | ] UsesOne
                [ UsesTwo | context test UsesTwo | -> context-2 | stop 1 | create 2 | start 2 | <- context-2 | UsesTwo.a
                ] UsesTwo
                [ AfterClassDirty | context test AfterClassDirty | -> context-1 | stop 2 | start 1 | <- context-1
                AfterClassDirty.a | AfterClassDirty.afterEach | afterAll | stop 1 | destroy 1 | ] AfterClassDirty
                """, "UsesOne", "UsesTwo", "AfterClassDirty");
    }

    @Test
    void contextsThatAreAlwaysPausedRestartInTheWindow() {
        spring.pausing("always");
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | start 1 | <- context-1 | UsesOne.a | stop 1
                ] UsesOne
                [ AfterClassDirty | context test AfterClassDirty | -> context-1 | start 1 | <- context-1
                AfterClassDirty.a | AfterClassDirty.afterEach | afterAll | stop 1 | destroy 1 | ] AfterClassDirty
                """, "UsesOne", "AfterClassDirty");
    }

    @Test
    void hitRestartsThePausedParentInTheWindow() {
        spring.pausing("on_context_switch");
        expect("""
                [ Child | context test Child | -> context-1 | create 1 | start 1 | create 2 | start 2 | <- context-1
                Child.a | ] Child
                [ UsesThree | context test UsesThree | -> context-3 | stop 2 | stop 1 | create 3 | start 3 | <- context-3
                UsesThree.a | ] UsesThree
                [ ChildDirtyExhaustive | context test ChildDirtyExhaustive
                -> context-1 | stop 3 | start 1 | start 2 | <- context-1
                ChildDirtyExhaustive.a | stop 2 | destroy 2 | stop 1 | destroy 1 | ] ChildDirtyExhaustive
                """, "Child", "UsesThree", "ChildDirtyExhaustive");
    }

    @Test
    void restartBeforeConstructorInjectionIsInTheWindow() {
        spring.pausing("on_context_switch");
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | start 1 | <- context-1 | UsesOne.a | ] UsesOne
                [ UsesTwo | context test UsesTwo | -> context-2 | stop 1 | create 2 | start 2 | <- context-2 | UsesTwo.a
                ] UsesTwo
                [ ConstructorInjected | context test ConstructorInjected | -> context-1 | stop 2 | start 1 | <- context-1
                ConstructorInjected.beforeAll | ConstructorInjected.<init> | ConstructorInjected.a
                ConstructorInjected.<init> | ConstructorInjected.b | ] ConstructorInjected
                """, "UsesOne", "UsesTwo", "ConstructorInjected");
    }

    @Test
    void restartWithOwnListenersIsDetected() {
        spring.pausing("on_context_switch");
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | start 1 | <- context-1 | UsesOne.a | ] UsesOne
                [ UsesTwo | context test UsesTwo | -> context-2 | stop 1 | create 2 | start 2 | <- context-2 | UsesTwo.a
                ] UsesTwo
                [ OwnListeners | context test OwnListeners | stop 2 | start 1 | !! context-1 | OwnListeners.a | ] OwnListeners
                """, "UsesOne", "UsesTwo", "OwnListeners");
    }

    @Test
    void constructorInjectionIsDetectedAndTheSegmentEndsBeforeTheTest() {
        expect("""
                [ ConstructorInjected | context test ConstructorInjected | ConstructorInjected.beforeAll
                !! context-1 | create 1 | ConstructorInjected.<init> | -> context-1 | <- context-1 | ConstructorInjected.a
                ConstructorInjected.<init> | ConstructorInjected.b | ] ConstructorInjected
                [ UsesOne | context test UsesOne | UsesOne.a | ] UsesOne
                """, "ConstructorInjected", "UsesOne");
    }

    @Test
    void rebootByConstructorInjectionDoesNotIncludeThePreviousTestOrTeardown() {
        String name = "ConstructorInjectedDirty";
        expect("""
                [ NAME | context test NAME
                !! context-1 | create 1 | NAME.<init> | -> context-1 | <- context-1 | NAME.a | NAME.afterEach | destroy 1 | --
                !! context-1 | create 1 | NAME.<init> | -> context-1 | <- context-1 | NAME.b | NAME.afterEach | destroy 1 | -- | afterAll | ] NAME
                """.replace("NAME", name), name);
    }

    @Test
    void beforeAllParameterIsDetected() {
        expect("""
                [ BeforeAllInjected | context test BeforeAllInjected | !! context-1 | create 1 | BeforeAllInjected.beforeAll
                -> context-1 | <- context-1 | BeforeAllInjected.a | ] BeforeAllInjected
                """, "BeforeAllInjected");
    }

    @Test
    void ownListenersAreDetected() {
        expect("""
                [ OwnListeners | context test OwnListeners | !! context-1 | create 1 | OwnListeners.a | ] OwnListeners
                [ UsesOne | context test UsesOne | -> context-1 | <- context-1 | UsesOne.a | ] UsesOne
                """, "OwnListeners", "UsesOne");
    }

    @Test
    void replacedCustomizersStillGetAWindow() {
        expect("""
                [ NoCustomizers | context test NoCustomizers | -> context-1 | create 3 | <- context-1 | NoCustomizers.a
                ] NoCustomizers
                [ UsesThree | context test UsesThree | -> context-2 | create 3 | <- context-2 | UsesThree.a | ] UsesThree
                """, "NoCustomizers", "UsesThree");
    }

    @ParameterizedTest
    @CsvSource({"Outer", "InheritedOuter"})
    void nestedClassesBelongToTheRunningTopLevelClass(String name) {
        // "Other" adds a configuration class to the inherited one.
        expect("""
                [ NAME | context test NAME | -> context-1 | create 1 | <- context-1 | NAME.a | Same.a
                -> context-2 | create 1 | create 2 | <- context-2 | Other.a | ] NAME
                """.replace("NAME", name), name);
    }

    @ParameterizedTest
    @CsvSource({"ResourceUser", "ResourceListenerUser"})
    void contextIsNotLoadedBeforeItsResourceIsStarted(String name) {
        expect("""
                [ NAME | context test NAME | start resource | -> context-1 | create needy | <- context-1 | NAME.a | ] NAME
                """.replace("NAME", name), name);
    }

    @Test
    void servletListenerFindsTheContextLoaded() {
        expect("""
                [ Web | context test Web | -> context-1 | create 1 | <- context-1 | Web.a | Web.b | ] Web
                [ WebDirtyPerClass | context test WebDirtyPerClass | WebDirtyPerClass.a | destroy 1
                -> context-1 | create 1 | <- context-1 | WebDirtyPerClass.b | destroy 1 | ] WebDirtyPerClass
                """, "Web", "WebDirtyPerClass");
    }

    @Test
    void managerWithoutTheExtensionGetsAWindow() {
        expect("""
                [ Programmatic | Programmatic.before | context test UsesOne | -> context-1 | create 1 | <- context-1
                Programmatic.a | ] Programmatic
                """, "Programmatic");
    }

    @Test
    void springBootRunnersAndReadyListenersAreInTheWindow() {
        expect("""
                [ DetectedApp | context test DetectedApp | -> context-1 | create app | runner | ready | <- context-1
                DetectedApp.a | ] DetectedApp
                [ NamedApp | context test NamedApp | NamedApp.a | ] NamedApp
                [ EmptyDeclarationApp | context test EmptyDeclarationApp | EmptyDeclarationApp.a | ] EmptyDeclarationApp
                """, "app.DetectedApp", "app.NamedApp", "app.EmptyDeclarationApp");
    }

    @Test
    void springBootConstructorInjectionIsDetected() {
        String name = "ConstructorInjectedApp";
        expect("""
                [ NAME | context test NAME | !! context-1 | create app | runner | ready | NAME.<init>
                -> context-1 | <- context-1 | NAME.a | ] NAME
                """.replace("NAME", name), "app." + name);
    }

    @Test
    void spockSharesAContext() {
        expect("""
                context test SharedSpec | context test OtherSharedSpec
                [ SharedSpec | SharedSpec.setupSpec | -> context-1 | create 1 | <- context-1
                SharedSpec.setup | SharedSpec.row 1 | SharedSpec.cleanup
                SharedSpec.setup | SharedSpec.row 2 | SharedSpec.cleanup | SharedSpec.cleanupSpec | ] SharedSpec
                [ OtherSharedSpec | OtherSharedSpec.setupSpec | OtherSharedSpec.setup | OtherSharedSpec.feature
                OtherSharedSpec.cleanup | OtherSharedSpec.cleanupSpec | ] OtherSharedSpec
                """, "SharedSpec", "OtherSharedSpec");
    }

    @Test
    void spockRebootsBetweenIterationsAndKeepsCleanupWithTheSpecification() {
        expect("""
                context test DirtyRowsSpec | [ DirtyRowsSpec | DirtyRowsSpec.setupSpec
                -> context-1 | create 1 | <- context-1
                DirtyRowsSpec.setup | DirtyRowsSpec.row 1 | DirtyRowsSpec.cleanup | destroy 1
                -> context-1 | create 1 | <- context-1
                DirtyRowsSpec.setup | DirtyRowsSpec.row 2 | DirtyRowsSpec.cleanup | destroy 1
                DirtyRowsSpec.cleanupSpec | ] DirtyRowsSpec
                """, "DirtyRowsSpec");
    }

    @Test
    void spockDirtyBeforeMethod() {
        expect("""
                context test DirtyBeforeSpec | [ DirtyBeforeSpec | DirtyBeforeSpec.setupSpec
                -> context-1 | create 1 | <- context-1 | destroy 1 | -> context-1 | create 1 | <- context-1
                DirtyBeforeSpec.setup | DirtyBeforeSpec.feature | DirtyBeforeSpec.cleanup | DirtyBeforeSpec.cleanupSpec
                ] DirtyBeforeSpec
                """, "DirtyBeforeSpec");
    }

    @Test
    void spockDirtyClass() {
        expect("""
                context test DirtyClassSpec | context test OtherSharedSpec
                [ DirtyClassSpec | DirtyClassSpec.setupSpec | -> context-1 | create 1 | <- context-1 | DirtyClassSpec.setup
                DirtyClassSpec.feature | DirtyClassSpec.cleanup | DirtyClassSpec.cleanupSpec | destroy 1 | ] DirtyClassSpec
                [ OtherSharedSpec | OtherSharedSpec.setupSpec | -> context-1 | create 1 | <- context-1
                OtherSharedSpec.setup | OtherSharedSpec.feature | OtherSharedSpec.cleanup | OtherSharedSpec.cleanupSpec
                ] OtherSharedSpec
                """, "DirtyClassSpec", "OtherSharedSpec");
    }

    @Test
    void aotModeIsUncertain() {
        spring.spring("spring.aot.enabled", "true");
        assertEquals(1, spring.run("UsesOne").stream().filter(event -> event.startsWith("uncertain Spring AOT")).count());
    }

    @Test
    void parallelMethodsShareOneWindow() {
        spring.junit("junit.jupiter.execution.parallel.enabled", "true")
                .junit("junit.jupiter.execution.parallel.config.strategy", "fixed")
                .junit("junit.jupiter.execution.parallel.config.fixed.parallelism", "4");
        for (int i = 0; i < 20; i++) {
            assertEquals(List.of("[ ParallelMethods", "context test ParallelMethods", "-> context-1", "create 1",
                    "<- context-1", "] ParallelMethods"), spring.execute(true, "ParallelMethods"));
        }
    }

    @Test
    void loadInAnotherThreadDuringAWindowIsUncertain() {
        List<String> reasons = new CopyOnWriteArrayList<>();
        MergedContextConfiguration configuration = new MergedContextConfiguration(getClass(), null, null, null, null);
        BootIsolation[] isolation = new BootIsolation[1];
        BootRecorder recorder = new BootRecorder() {
            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public void bootStarted(String contextId) {
                Thread other = new Thread(
                        () -> isolation[0].contextCreated(new GenericApplicationContext(), configuration));
                other.start();
                try {
                    other.join();
                }
                catch (InterruptedException ex) {
                    throw new AssertionError(ex);
                }
            }

            @Override
            public void bootFinished(String contextId) {
            }

            @Override
            public void bootDetected(String contextId) {
                reasons.add("detected");
            }

            @Override
            public void endSegment() {
            }

            @Override
            public void contextBooted() {
            }

            @Override
            public void contextRebooted() {
            }

            @Override
            public void contextEvicted() {
            }

            @Override
            public void contextUsed(String testClass) {
            }

            @Override
            public void uncertain(String reason) {
                reasons.add(reason);
            }
        };
        isolation[0] = BootIsolation.create(recorder);
        isolation[0].enter(new DefaultTestContext(getClass(), configuration,
                new LoadedContexts()));
        assertEquals(1, reasons.size());
        assertTrue(reasons.get(0).startsWith("Application contexts were loaded by two threads"), reasons.get(0));
    }

    /** Loads an empty context, so that the test above needs no test class of its own. */
    private static final class LoadedContexts
            extends DefaultCacheAwareContextLoaderDelegate {

        private LoadedContexts() {
            super(new DefaultContextCache(1));
        }

        @Override
        protected ApplicationContext loadContextInternal(
                MergedContextConfiguration configuration) {
            GenericApplicationContext context = new GenericApplicationContext();
            context.refresh();
            return context;
        }
    }
}
