package com.triumphinteractive.testgate.spring.boot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import com.triumphinteractive.testgate.runtime.RecorderCalls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import org.springframework.core.SpringVersion;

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
                [ First | First.beforeAll | context test First | -> context-1 | create 1 | <- context-1
                First.beforeEach | First.a | First.afterEach | First.beforeEach | First.b | First.afterEach
                First.afterAll | ] First
                [ UsesOne | context test UsesOne | UsesOne.a | ] UsesOne
                [ NotSpring | NotSpring.a | ] NotSpring
                """, "First", "UsesOne", "NotSpring");
        assertEquals(List.of(1, 0, 0), spring.statistics());
    }

    @Test
    void beanThatASharedContextCreatesLateHasAWindow() {
        expect("""
                [ LateUser | context test LateUser | -> context-1 | create 4 | <- context-1
                +> container-2 | create late | <+ container-2 | LateUser.a | ] LateUser
                [ LateUserAgain | context test LateUserAgain | LateUserAgain.a | ] LateUserAgain
                """, "LateUser", "LateUserAgain");
        assertEquals(List.of(1, 0, 0), spring.statistics());
    }

    /** The window ends when Spring knows that it will not keep the object. The log leaves out a window with nothing in it. */
    @Test
    void objectThatAFactoryBeanMakesForEachUserIsMadeAfterItsWindow() {
        expect("""
                [ EachUser | context test EachUser | -> context-1 | <- context-1 | create each | EachUser.a | ] EachUser
                """, "EachUser");
    }

    @Test
    void contextThatALateBeanStartsCreatesInWindowsToo() {
        expect("""
                [ NestingUser | context test NestingUser | -> context-1 | <- context-1
                +> container-2 | create inner | <+ container-2 | +> container-4 | create deep | <+ container-4 | NestingUser.a
                ] NestingUser
                """, "NestingUser");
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
        // No reboot: another test class had booted that configuration, and the recorder compares no configurations.
        assertEquals(List.of(4, 0, 1), spring.statistics());
    }

    /**
     * A reboot is a boot for a test class that has booted its context before. Whether the configuration of another test
     * class is the same one, only the classes of the project could say, and the recorder does not ask them.
     */
    @Test
    void returningToAnEvictedContextIsABootAndAnEviction() {
        spring.maxSize(1);
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | <- context-1 | UsesOne.a | ] UsesOne
                [ UsesTwo | context test UsesTwo | -> context-2 | destroy 1 | create 2 | <- context-2 | UsesTwo.a | ] UsesTwo
                [ AfterClassDirty | context test AfterClassDirty | -> context-1 | destroy 2 | create 1 | <- context-1
                AfterClassDirty.a | AfterClassDirty.afterEach | afterAll | destroy 1 | ] AfterClassDirty
                """, "UsesOne", "UsesTwo", "AfterClassDirty");
        assertEquals(List.of(3, 0, 2), spring.statistics());
    }

    @Test
    void dirtyBeforeClass() {
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | <- context-1 | UsesOne.a | ] UsesOne
                [ BeforeClassDirty | destroy 1 | context test BeforeClassDirty | -> context-1 | create 1 | <- context-1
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
        assertEquals(List.of(3, 1, 0), spring.statistics());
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
                [ Child | context test Child | -> context-1 | -> context-2 | create 1 | <- context-2 | create 2
                <- context-1 | Child.a | ] Child
                [ Sibling | context test Sibling | -> context-3 | create 3 | <- context-3 | Sibling.a | ] Sibling
                """, "Child", "Sibling");
        assertEquals(List.of(3, 0, 0), spring.statistics());
    }

    @Test
    void exhaustiveModeClosesTheParentToo() {
        expect("""
                [ Child | context test Child | -> context-1 | -> context-2 | create 1 | <- context-2 | create 2
                <- context-1 | Child.a | ] Child
                [ ChildDirtyExhaustive | context test ChildDirtyExhaustive | ChildDirtyExhaustive.a | destroy 2 | destroy 1
                ] ChildDirtyExhaustive
                [ Sibling | context test Sibling | -> context-3 | -> context-2 | create 1 | <- context-2 | create 3
                <- context-3 | Sibling.a | ] Sibling
                """, "Child", "ChildDirtyExhaustive", "Sibling");
        assertEquals(List.of(4, 0, 0), spring.statistics());
    }

    @Test
    void currentLevelModeKeepsTheParent() {
        expect("""
                [ Child | context test Child | -> context-1 | -> context-2 | create 1 | <- context-2 | create 2
                <- context-1 | Child.a | ] Child
                [ ChildDirtyCurrentLevel | context test ChildDirtyCurrentLevel | ChildDirtyCurrentLevel.a | destroy 2
                ] ChildDirtyCurrentLevel
                [ Sibling | context test Sibling | -> context-3 | create 3 | <- context-3 | Sibling.a | ] Sibling
                """, "Child", "ChildDirtyCurrentLevel", "Sibling");
    }

    @Test
    void eachFailedStartIsAWindow() {
        spring.spring("spring.test.context.failure.threshold", "2");
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | <- context-1 | UsesOne.a | ] UsesOne
                [ StartFails | context test StartFails
                -> context-2 | create broken | <- context-2 | failed a()
                -> context-2 | create broken | <- context-2 | failed b() | ] StartFails
                [ AfterClassDirty | context test AfterClassDirty | AfterClassDirty.a
                AfterClassDirty.afterEach | afterAll | destroy 1 | ] AfterClassDirty
                """, "UsesOne", "StartFails", "AfterClassDirty");
        assertEquals(List.of(1, 0, 0), spring.statistics());
    }

    @Test
    void attemptAboveTheFailureThresholdBootsNothing() {
        expect("""
                [ StartFails | context test StartFails | -> context-1 | create broken | <- context-1 | failed a()
                -> context-1 | <- context-1 | failed b() | ] StartFails
                """, "StartFails");
    }

    @Test
    void contextSwitchPausesAndRestartsInWindows() {
        spring.pausing("on_context_switch");
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | start 1 | <- context-1 | UsesOne.a | ] UsesOne
                [ UsesTwo | context test UsesTwo | -> context-2 | stop 1 | create 2 | start 2 | <- context-2 | UsesTwo.a
                ] UsesTwo
                [ AfterClassDirty | context test AfterClassDirty
                -> context-1 | stop 2 | <- context-1 | -> context-1 | start 1 | <- context-1
                AfterClassDirty.a | AfterClassDirty.afterEach | afterAll | stop 1 | destroy 1 | ] AfterClassDirty
                """, "UsesOne", "UsesTwo", "AfterClassDirty");
        assertEquals(List.of(2, 0, 0), spring.statistics());
    }

    @Test
    void contextsThatAreAlwaysPausedRestartInAWindow() {
        spring.pausing("always");
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | start 1 | <- context-1 | UsesOne.a | stop 1
                ] UsesOne
                [ AfterClassDirty | context test AfterClassDirty | -> context-1 | start 1 | <- context-1
                AfterClassDirty.a | AfterClassDirty.afterEach | afterAll | stop 1 | destroy 1 | ] AfterClassDirty
                """, "UsesOne", "AfterClassDirty");
    }

    @Test
    void hitRestartsThePausedParentInAWindow() {
        spring.pausing("on_context_switch");
        expect("""
                [ Child | context test Child | -> context-1 | -> context-2 | create 1 | start 1 | <- context-2
                create 2 | start 2 | <- context-1 | Child.a | ] Child
                [ UsesThree | context test UsesThree | -> context-3 | stop 2 | stop 1 | create 3 | start 3 | <- context-3
                UsesThree.a | ] UsesThree
                [ ChildDirtyExhaustive | context test ChildDirtyExhaustive
                -> context-1 | stop 3 | <- context-1 | -> context-1 | start 1 | <- context-1 | -> context-1 | start 2
                <- context-1
                ChildDirtyExhaustive.a | stop 2 | destroy 2 | stop 1 | destroy 1 | ] ChildDirtyExhaustive
                """, "Child", "UsesThree", "ChildDirtyExhaustive");
    }

    @ParameterizedTest
    @CsvSource({"ConstructorInjected, true", "OwnListeners, false"})
    void restartIsInAWindowWhoeverAsksForTheContext(String name, boolean constructor) {
        spring.pausing("on_context_switch");
        String body = constructor
                ? "NAME.beforeAll | NAME.<init> | NAME.a | NAME.<init> | NAME.b" : "NAME.a";
        expect("""
                [ UsesOne | context test UsesOne | -> context-1 | create 1 | start 1 | <- context-1 | UsesOne.a | ] UsesOne
                [ UsesTwo | context test UsesTwo | -> context-2 | stop 1 | create 2 | start 2 | <- context-2 | UsesTwo.a
                ] UsesTwo
                [ NAME | context test NAME | -> context-1 | stop 2 | <- context-1 | -> context-1 | start 1 | <- context-1
                BODY | ] NAME
                """.replace("BODY", body).replace("NAME", name), "UsesOne", "UsesTwo", name);
    }

    @Test
    void constructorInjectionLoadsInAWindow() {
        expect("""
                [ ConstructorInjected | ConstructorInjected.beforeAll | context test ConstructorInjected
                -> context-1 | create 1 | <- context-1 | ConstructorInjected.<init> | ConstructorInjected.a
                ConstructorInjected.<init> | ConstructorInjected.b | ] ConstructorInjected
                [ UsesOne | context test UsesOne | UsesOne.a | ] UsesOne
                """, "ConstructorInjected", "UsesOne");
    }

    @Test
    void constructorInjectionReboots() {
        String name = "ConstructorInjectedDirty";
        expect("""
                [ NAME | context test NAME
                -> context-1 | create 1 | <- context-1 | NAME.<init> | NAME.a | NAME.afterEach | destroy 1
                -> context-1 | create 1 | <- context-1 | NAME.<init> | NAME.b | NAME.afterEach | destroy 1
                afterAll | ] NAME
                """.replace("NAME", name), name);
    }

    @Test
    void beforeAllParameterLoadsInAWindow() {
        expect("""
                [ BeforeAllInjected | context test BeforeAllInjected | -> context-1 | create 1 | <- context-1
                BeforeAllInjected.beforeAll | BeforeAllInjected.a | ] BeforeAllInjected
                """, "BeforeAllInjected");
    }

    @Test
    void ownListenersLoadInAWindow() {
        expect("""
                [ OwnListeners | context test OwnListeners | -> context-1 | create 1 | <- context-1 | OwnListeners.a
                ] OwnListeners
                [ UsesOne | context test UsesOne | UsesOne.a | ] UsesOne
                """, "OwnListeners", "UsesOne");
    }

    @Test
    void customizersCanBeReplaced() {
        expect("""
                [ NoCustomizers | context test NoCustomizers | -> context-1 | create 3 | <- context-1 | NoCustomizers.a
                ] NoCustomizers
                """, "NoCustomizers");
    }

    @Test
    void delegateThatExtendsTheDefaultOne() {
        expect("""
                [ SubclassedDelegate | context test SubclassedDelegate | -> context-1 | own load
                -> context-1 | create 1 | <- context-1 | <- context-1 | SubclassedDelegate.a | ] SubclassedDelegate
                [ UsesOne | context test UsesOne | UsesOne.a | ] UsesOne
                """, "SubclassedDelegate", "UsesOne");
        assertEquals(List.of(1, 0, 0), spring.statistics());
    }

    @Test
    void delegateWithItsOwnImplementation() {
        expect("""
                [ WrappedDelegate | context test WrappedDelegate | -> context-1 | -> context-1 | create 1
                <- context-1 | <- context-1 | WrappedDelegate.a | ] WrappedDelegate
                """, "WrappedDelegate");
        assertEquals(List.of(1, 0, 0), spring.statistics());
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
    @CsvSource({"ResourceUser", "ResourceListenerUser", "LaterListenerUser"})
    void contextIsNotLoadedBeforeItsResourceIsStarted(String name) {
        expect("""
                [ NAME | start resource | context test NAME | -> context-1 | create needy | <- context-1 | NAME.a | ] NAME
                """.replace("NAME", name), name);
    }

    @Test
    void servletListenerLoadsInAWindow() {
        expect("""
                [ Web | context test Web | -> context-1 | create 1 | <- context-1 | Web.a | Web.b | ] Web
                [ WebDirtyPerClass | context test WebDirtyPerClass | WebDirtyPerClass.a | destroy 1
                -> context-1 | create 1 | <- context-1 | WebDirtyPerClass.b | destroy 1 | ] WebDirtyPerClass
                """, "Web", "WebDirtyPerClass");
    }

    @Test
    void theRunningClassUsesTheContextOfAnotherOne() {
        expect("""
                [ Programmatic | Programmatic.before | context test Programmatic | -> context-1 | create 1 | <- context-1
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
    void springBootConstructorInjectionLoadsInAWindow() {
        String name = "ConstructorInjectedApp";
        expect("""
                [ NAME | context test NAME | -> context-1 | create app | runner | ready | <- context-1 | NAME.<init>
                NAME.a | ] NAME
                """.replace("NAME", name), "app." + name);
    }

    @Test
    void spockSharesAContext() {
        expect("""
                [ SharedSpec | SharedSpec.setupSpec | context test SharedSpec | -> context-1 | create 1 | <- context-1
                SharedSpec.setup | SharedSpec.row 1 | SharedSpec.cleanup
                SharedSpec.setup | SharedSpec.row 2 | SharedSpec.cleanup | SharedSpec.cleanupSpec | ] SharedSpec
                [ OtherSharedSpec | context test OtherSharedSpec | OtherSharedSpec.setupSpec | OtherSharedSpec.setup
                OtherSharedSpec.feature | OtherSharedSpec.cleanup | OtherSharedSpec.cleanupSpec | ] OtherSharedSpec
                """, "SharedSpec", "OtherSharedSpec");
    }

    @Test
    void spockRebootsBetweenIterationsAndKeepsCleanupWithTheSpecification() {
        expect("""
                [ DirtyRowsSpec | DirtyRowsSpec.setupSpec
                context test DirtyRowsSpec | -> context-1 | create 1 | <- context-1
                DirtyRowsSpec.setup | DirtyRowsSpec.row 1 | DirtyRowsSpec.cleanup | destroy 1
                -> context-1 | create 1 | <- context-1
                DirtyRowsSpec.setup | DirtyRowsSpec.row 2 | DirtyRowsSpec.cleanup | destroy 1
                DirtyRowsSpec.cleanupSpec | ] DirtyRowsSpec
                """, "DirtyRowsSpec");
    }

    @Test
    void spockDirtyBeforeMethod() {
        expect("""
                [ DirtyBeforeSpec | DirtyBeforeSpec.setupSpec | context test DirtyBeforeSpec
                -> context-1 | create 1 | <- context-1 | destroy 1 | -> context-1 | create 1 | <- context-1
                DirtyBeforeSpec.setup | DirtyBeforeSpec.feature | DirtyBeforeSpec.cleanup | DirtyBeforeSpec.cleanupSpec
                ] DirtyBeforeSpec
                """, "DirtyBeforeSpec");
    }

    @Test
    void spockDirtyClass() {
        expect("""
                [ DirtyClassSpec | DirtyClassSpec.setupSpec | context test DirtyClassSpec
                -> context-1 | create 1 | <- context-1 | DirtyClassSpec.setup
                DirtyClassSpec.feature | DirtyClassSpec.cleanup | DirtyClassSpec.cleanupSpec | destroy 1 | ] DirtyClassSpec
                [ OtherSharedSpec | OtherSharedSpec.setupSpec | context test OtherSharedSpec
                -> context-1 | create 1 | <- context-1
                OtherSharedSpec.setup | OtherSharedSpec.feature | OtherSharedSpec.cleanup | OtherSharedSpec.cleanupSpec
                ] OtherSharedSpec
                """, "DirtyClassSpec", "OtherSharedSpec");
    }

    @Test
    void aotModeIsUncertain() {
        spring.spring("spring.aot.enabled", "true");
        List<String> events = spring.run("UsesOne");
        assertTrue(events.stream().anyMatch(event -> event.startsWith("uncertain Spring AOT")), events.toString());
    }

    @Test
    void aSpringVersionWithoutAKnownDelegateIsUncertain() {
        List<String> calls = new ArrayList<>();
        RecorderCalls.install(true, calls::add);
        try {
            RecorderCalls.managerCreatedWithoutDelegate();
        }
        finally {
            RecorderCalls.uninstall();
        }
        assertEquals(1, calls.size());
        assertTrue(calls.get(0).startsWith("uncertain A test uses the Spring TestContext framework"), calls.get(0));
    }

    @Test
    void parallelMethodsLoadOneContext() {
        spring.junit("junit.jupiter.execution.parallel.enabled", "true")
                .junit("junit.jupiter.execution.parallel.config.strategy", "fixed")
                .junit("junit.jupiter.execution.parallel.config.fixed.parallelism", "4");
        for (int i = 0; i < 200; i++) {
            List<String> events = spring.execute(true, "ParallelMethods");
            assertEquals(1, events.stream().filter(event -> event.equals("create 1")).count(), events.toString());
            assertTrue(events.stream().noneMatch(event -> event.startsWith("uncertain")), events.toString());
            // Threads that asked before the context was there have a window too.
            int first = events.indexOf("-> context-1");
            assertTrue(first >= 0 && first < events.indexOf("create 1"), events.toString());
            assertEquals(events.stream().filter(event -> event.startsWith("->")).count(),
                    events.stream().filter(event -> event.startsWith("<-")).count(), events.toString());
        }
    }
}
