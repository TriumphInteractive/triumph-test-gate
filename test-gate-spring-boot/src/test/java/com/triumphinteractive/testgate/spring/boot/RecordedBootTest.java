package com.triumphinteractive.testgate.spring.boot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;

import javax.tools.ToolProvider;

import com.triumphinteractive.testgate.runtime.TestGateRecorder;
import com.triumphinteractive.testgate.spring.boot.fixtures.recorded.RunRecorded;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import org.springframework.boot.json.BasicJsonParser;

/** Runs Spring Boot tests in a JVM of their own with the packaged agent, and reads the shard that it writes. */
class RecordedBootTest {

    private static final String PACKAGE = RunRecorded.class.getPackageName();

    @TempDir
    Path directory;

    @Test
    void theContextBelongsToTheBootSetAndNotToTheTestsThatShareIt() throws Exception {
        Map<String, Object> shard = record(List.of(), "FirstRecorded", "SecondRecorded");

        assertEquals(new TreeMap<>(Map.of(
                "RecordedApp", List.of("<init>()V", "orders(LWarmer;)LOrders;", "warmer()LWarmer;"),
                "Orders", List.of("<init>()V", "warmUp()V"),
                "Warmer", List.of("<init>()V", "load()V"))), members(shard, "boot"));
        assertEquals(new TreeMap<>(Map.of(
                "FirstRecorded", List.of("FirstRecorded", "Orders"),
                "SecondRecorded", List.of("Orders", "SecondRecorded"))), members(shard, "tests"));
        assertEquals(List.of("FirstRecorded", "SecondRecorded"), strings(shard.get("contextTests")));
        assertStatistics(shard, 1, 0);
    }

    /** The third class boots the context of the first one again. That is one more boot, and another eviction. */
    @Test
    void evictionsAreReported() throws Exception {
        Map<String, Object> shard = record(List.of("-Dspring.test.context.cache.maxSize=1"),
                "FirstRecorded", "OtherContextRecorded", "SecondRecorded");

        assertEquals(List.of("Orders", "SecondRecorded"), members(shard, "tests").get("SecondRecorded"));
        assertStatistics(shard, 3, 2);
    }

    /**
     * The key of a context is an object of Spring that asks the customizers of the project when it is compared. The
     * recorder compares no key and puts none into a table, so it does not run their code.
     */
    @Test
    void theRecorderCallsNoMethodOfTheKeyOfAContext() throws Exception {
        Map<String, Object> shard = record(List.of(), "WatchedFirstRecorded", "WatchedSecondRecorded");

        assertEquals(null, members(shard, "boot").get("Asked"), shard::toString);
        assertFalse(members(shard, "tests").get("WatchedFirstRecorded").contains("Asked"), shard::toString);
        assertFalse(members(shard, "tests").get("WatchedSecondRecorded").contains("Asked"), shard::toString);
        // Spring has compared them: both test classes have the same context.
        assertTrue(members(shard, "tests").get("WatchedSecondRecorded").contains("WatchingCustomizer"), shard::toString);
        assertStatistics(shard, 1, 0);
    }

    /** The context stops and starts again. That needs a boot window, but it is no boot. */
    @Test
    void aRestartIsNoBoot() throws Exception {
        Map<String, Object> shard = record(List.of("-Dspring.test.context.cache.pause=always"),
                "FirstRecorded", "SecondRecorded");

        assertStatistics(shard, 1, 0);
    }

    @Test
    void aLoadInAConstructorWithoutCustomizersIsABoot() throws Exception {
        Map<String, Object> shard = record(List.of(), "EarlyLoad");

        assertEquals(List.of("<init>()V", "load()V"), members(shard, "boot").get("Warmer"));
        assertEquals(List.of("<init>()V", "warmUp()V"), members(shard, "boot").get("Orders"));
        assertEquals(List.of("EarlyLoad", "Orders"), members(shard, "tests").get("EarlyLoad"));
        assertStatistics(shard, 1, 0);
    }

    @Test
    void theTestBodyStaysOutOfTheBootSetWithOwnListeners() throws Exception {
        Map<String, Object> shard = record(List.of(), "CustomLoad");

        assertEquals(List.of("<init>()V", "warmUp()V"), members(shard, "boot").get("Orders"));
        assertEquals(List.of("CustomLoad", "Orders"), members(shard, "tests").get("CustomLoad"));
    }

    @Test
    void aHierarchyWithOwnListenersIsAContextTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "Primed", "Hierarchy");

        assertStatistics(shard, 2, 0);
        assertEquals(List.of("Hierarchy", "Orders"), members(shard, "tests").get("Hierarchy"));
        assertEquals(List.of("Hierarchy", "Primed"), strings(shard.get("contextTests")));
    }

    /** The same test class boots its context again, which is a second boot. */
    @Test
    void closingADirtyContextBelongsToTheTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "DirtyRecorded");

        assertEquals(List.of("<init>()V", "open()V"), members(shard, "boot").get("Connection"));
        assertEquals(List.of("Connection", "DirtyRecorded"), members(shard, "tests").get("DirtyRecorded"));
        assertStatistics(shard, 2, 0);
    }

    @Test
    void aDelegateDefinedWithoutANameIsObserved() throws Exception {
        Map<String, Object> shard = record(List.of(), "UnnamedDelegateRecorded");

        assertTrue(members(shard, "boot").getOrDefault("OtherDelegate", List.of())
                .contains("startup()Ljava/lang/String;"), shard::toString);
    }

    /** Whether a load is a hit is a question to Spring. The delegate of an application is not asked: its loads are boots. */
    @Test
    void theRecorderCallsNoMethodOfADelegateOfTheProject() throws Exception {
        Map<String, Object> shard = record(List.of(), "UnnamedDelegateRecorded");

        assertEquals(List.of(), Stream.of("boot", "tests").flatMap(part -> members(shard, part).entrySet().stream())
                .filter(entry -> (entry.getKey() + entry.getValue()).contains("Asked")).toList(), shard::toString);
    }

    /**
     * Spring's delegate asks its context cache for the context, and the recorder reads the answer. It asks nothing
     * itself, because the cache may be one of the project.
     */
    @Test
    void theRecorderCallsNoMethodOfAContextCacheOfTheProject() throws Exception {
        Map<String, Object> shard = record(List.of(), "OwnCacheFirstRecorded", "OwnCacheSecondRecorded");

        assertEquals(List.of(), Stream.of("boot", "tests").flatMap(part -> members(shard, part).entrySet().stream())
                .filter(entry -> (entry.getKey() + entry.getValue()).contains("Asked")).toList(), shard::toString);
        assertMade(shard, "cached");
        assertUses(shard, "OwnCacheSecondRecorded", List.of(), List.of("OwnCacheConfiguration", "Made"));
        assertStatistics(shard, 1, 0);
    }

    /** That Spring's own delegate was seen says nothing about the one that this test uses. */
    @Test
    void aDelegateThatWasNotObservedIsUncertain() throws Exception {
        Map<String, Object> shard = recordAny(List.of(), "FirstRecorded", "HiddenDelegateRecorded");

        List<String> uncertain = strings(shard.get("uncertain"));
        assertEquals(1, uncertain.size(), shard::toString);
        assertTrue(uncertain.get(0).contains("OtherDelegate"), uncertain::toString);
    }

    @Test
    void aFailedBootIsInTheBootSetAndEndsItsWindow() throws Exception {
        Map<String, Object> shard = record(List.of(), "FailedBootRecorded");

        assertEquals(new TreeMap<>(Map.of("FailingConfiguration", List.of("<init>()V", "failing()Ljava/lang/Object;"))),
                members(shard, "boot"));
        assertEquals(List.of("Connection", "FailedBootRecorded"), members(shard, "tests").get("FailedBootRecorded"));
        assertEquals(List.of("FailedBootRecorded"), strings(shard.get("contextTests")));
    }

    /**
     * A lazy bean and the object of a factory bean are created in the first test that asks for them. The later tests get
     * them from the shared context and enter no method of the project for that.
     */
    @Test
    void whatASharedContextCreatesLateBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "LateFirstRecorded", "LateSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>()V", "early()Ljava/lang/StringBuffer;", "joiner()LJoinerFactory;",
                "late()Ljava/lang/StringBuilder;"), boot.get("LateConfiguration"));
        assertTrue(boot.get("JoinerFactory").contains("getObject()Ljava/util/StringJoiner;"), shard::toString);
        assertEquals(List.of("early()Ljava/lang/String;", "late()Ljava/lang/String;", "made()Ljava/lang/String;"),
                boot.get("Words"));
        List<String> second = members(shard, "tests").get("LateSecondRecorded");
        assertTrue(second.contains("LateSecondRecorded") && !second.contains("LateConfiguration")
                && !second.contains("Words"), shard::toString);
        assertEquals(List.of("LateFirstRecorded", "LateSecondRecorded"), strings(shard.get("contextTests")));
        assertStatistics(shard, 1, 0);
    }

    @Test
    void aContextThatATestMakesItselfBelongsToTheTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "OwnContextRecorded");

        assertEquals(Map.of(), members(shard, "boot"));
        assertEquals(List.of("JoinerFactory", "LateConfiguration", "OwnContextRecorded", "Words"),
                members(shard, "tests").get("OwnContextRecorded"));
        assertEquals(List.of(), strings(shard.get("contextTests")));
    }

    /** The creation begins on another thread while another context boots, and goes on after that boot. */
    @Test
    void aCreationThatOutlivesTheBootOfAnotherContextBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(NEVER_PAUSE, "SlowFirstRecorded", "SlowSecondRecorded");

        assertMade(shard, "slow");
        assertStatistics(shard, 2, 0);
    }

    /** Spring starts the creation on its executor during the boot and does not wait for it. */
    @Test
    void aCreationInTheBackgroundOfABootBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "BackgroundFirstRecorded", "BackgroundSecondRecorded");

        assertMade(shard, "background");
        assertStatistics(shard, 1, 0);
    }

    @Test
    void aContextThatClosesWhileItCreatesABeanIsNoProblem() throws Exception {
        Map<String, Object> shard = record(List.of("-Dspring.test.context.cache.maxSize=1"),
                "SlowBootRecorded", "EvictingRecorded");

        assertMade(shard, "slow");
        assertStatistics(shard, 2, 1);
    }

    /** The recorder asks a factory bean nothing: the answer may be all the work. */
    @Test
    void aFactoryBeanThatWorksWhenItIsAskedBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "AskedFirstRecorded", "AskedSecondRecorded");

        assertMade(shard, "asked");
    }

    /** To match types, the bean factory asks a factory bean what it makes, and creates one that it does not have yet. */
    @Test
    void whatAFactoryBeanDoesForAQuestionAboutTypesBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "TypedFirstRecorded", "TypedSecondRecorded");

        assertMade(shard, "typed", "single", "early");
    }

    @Test
    void aContextThatABeanStartsOnAnotherThreadKeepsWhatItCreatesToo() throws Exception {
        Map<String, Object> shard = record(List.of(), "ChildFirstRecorded", "ChildSecondRecorded");

        assertMade(shard, "child");
        assertStatistics(shard, 1, 0);
    }

    @Test
    void aBeanFromASupplierBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "SuppliedFirstRecorded", "SuppliedSecondRecorded");

        assertMade(shard, "supplied");
    }

    /** Nothing ties the second test class to what the first one started, so it has to be in the boot set. */
    @Test
    void aContextThatTestsKeepForEachOtherBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "SharedFirstRecorded", "SharedSecondRecorded");

        assertMade(shard, "processed", "shared");
        assertEquals(List.of("<init>()V", "lambda$processor$0(Lorg/springframework/beans/factory/config/"
                + "ConfigurableListableBeanFactory;)V", "processor()Lorg/springframework/beans/factory/config/"
                + "BeanFactoryPostProcessor;", "shared()Ljava/lang/StringBuilder;"),
                members(shard, "boot").get("SharedConfiguration"));
        assertEquals(List.of("SharedFirstRecorded", "SharedSecondRecorded"), strings(shard.get("contextTests")));
        assertStatistics(shard, 0, 0);
    }

    /** Spring Boot runs more than the refresh: runners and listeners, before and after it. */
    @Test
    void anApplicationThatTestsKeepForEachOtherBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "RunFirstRecorded", "RunSecondRecorded");

        assertMade(shard, "ran");
        assertEquals(List.of("RunFirstRecorded", "RunSecondRecorded"), strings(shard.get("contextTests")));
    }

    @Test
    void anApplicationThatATestStartsAndClosesBelongsToTheTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "RunOwnRecorded");

        assertEquals(Map.of(), members(shard, "boot"));
        assertTrue(members(shard, "tests").get("RunOwnRecorded").containsAll(List.of("Made", "RunnerConfiguration")),
                shard::toString);
        assertEquals(List.of(), strings(shard.get("contextTests")));
    }

    /** A subclass of a subclass names no type of Spring, and its {@code pause} still runs in the hit of another test. */
    @Test
    void anOverriddenPauseBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of("-Dspring.test.context.cache.pause=on_context_switch"),
                "FirstRecorded", "PausedRecorded", "SecondRecorded");

        assertMade(shard, "paused");
        assertStatistics(shard, 2, 0);
    }

    /** The next load counts the contexts that it closes. It asks only Spring for that. */
    @Test
    void theRecorderCallsNoMethodOfAContextOfTheProject() throws Exception {
        Map<String, Object> shard = record(NEVER_PAUSE, "WatchedRecorded", "FirstRecorded");

        assertEquals(null, members(shard, "boot").get("Watched"), shard::toString);
        assertEquals(List.of(), members(shard, "tests").values().stream().filter(used -> used.contains("Watched")).toList(),
                shard::toString);
        assertStatistics(shard, 2, 0);
    }

    @Test
    void aMethodWithTheNameOfAnObservedOneIsNoProblem() throws Exception {
        record(List.of(), "NamedRecorded");
    }

    @Test
    void anObjectThatAFactoryBeanMakesForEveryCallerBelongsToItsTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "PieceRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        // Spring asks the factory bean what it is before it knows that it will not keep the object.
        assertEquals(List.of("<init>()V", "getObjectType()Ljava/lang/Class;", "isSingleton()Z"), boot.get("EachFactory"),
                shard::toString);
        assertEquals(null, boot.get("PieceFactory"), shard::toString);
        assertEquals(null, boot.get("Made"), shard::toString);
        assertTrue(members(shard, "tests").get("PieceRecorded").containsAll(List.of("EachFactory", "Made", "PieceFactory")),
                shard::toString);
    }

    /** Prototypes, scoped proxies, what follows a failed creation, and the threads of a test: all of it stays scoped. */
    @Test
    void whatASharedContextMakesForOneTestBelongsToThatTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "OrdinaryRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        // The holder keeps its prototype, and the context keeps the holder.
        assertEquals(List.of("held()Ljava/lang/String;", "plain()Ljava/lang/String;", "smart()Ljava/lang/String;"),
                boot.get("Made"), shard::toString);
        assertEquals(List.of("<init>()V", "broken()Ljava/lang/Object;", "holder(Lorg/springframework/beans/factory/"
                + "ObjectProvider;)LHolder;", "left()LLeft;", "plain()LPlain;", "right()LRight;", "smart()LSmartFactory;"),
                boot.get("OrdinaryConfiguration"), shard::toString);
        assertEquals(null, boot.get("Session"), shard::toString);
        assertTrue(members(shard, "tests").get("OrdinaryRecorded").containsAll(List.of("Made", "Session", "Plain")),
                shard::toString);
    }

    /**
     * Spring MVC remembers which resolver supports a parameter. The second test class gets the answer of the first one
     * and never enters the resolver. What runs for every request stays with the tests.
     */
    @Test
    void theChoiceOfAnArgumentResolverBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "ResolverFirstRecorded", "ResolverSecondRecorded",
                "ResolverThirdRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>()V", "supportsParameter(Lorg/springframework/core/MethodParameter;)Z"),
                boot.get("OwnResolver"), shard::toString);
        assertEquals(List.of("resolver()Z"), boot.get("Chosen"), shard::toString);
        assertUses(shard, "ResolverSecondRecorded", List.of("Greeting", "OwnHandler", "OwnInterceptor", "Used"),
                List.of("OwnResolver", "Chosen"));
        assertUses(shard, "ResolverThirdRecorded", List.of("OwnResolver", "Used"), List.of("Chosen"));
        assertEquals(null, boot.get("Used"), shard::toString);
        assertEquals(List.of("<init>()V"), boot.get("Greeting"), shard::toString);
        assertEquals(List.of("<init>()V"), boot.get("OwnInterceptor"), shard::toString);
        // The bean of a request ends with it.
        assertTrue(!boot.get("ResolverConfiguration").contains("basket()Ljava/lang/StringBuilder;"), shard::toString);
        // Asked for every call, so every test class enters it.
        assertEquals(List.of("<init>()V"), boot.get("OwnHandler"), shard::toString);
    }

    /** The second test class gets the result from the cache. Behind an interface of the JDK, nothing else leads to it. */
    @Test
    void aMethodWhoseResultACacheKeepsBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "CacheFirstRecorded", "CacheSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertTrue(boot.get("Price").contains("get()Ljava/lang/String;"), shard::toString);
        assertEquals(List.of("price()Ljava/lang/String;", "refilled()Ljava/lang/String;"), boot.get("Chosen"),
                shard::toString);
        // A method without a cache, and one that only evicts, stay with their tests.
        assertEquals(List.of("<init>()V", "refill()Ljava/lang/String;"), boot.get("OwnShelf"), shard::toString);
        assertEquals(null, boot.get("Used"), shard::toString);
        assertUses(shard, "CacheSecondRecorded", List.of("OwnShelf", "Used"), List.of("Price", "Chosen"));
    }

    /**
     * Spring asks more than the method to decide what a cache gets: the condition before it looks, and the veto and the
     * key of the entry when it writes. A value that a future gets later is made after the method has returned. A later
     * test class reads the entries and enters, of all that, only the conditions.
     */
    @Test
    void whatDecidesAboutAnEntryOfACacheBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "DecisionFirstRecorded", "DecisionSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>", "evictKey", "evictWanted", "putWanted", "skip", "skipFirst", "skipSecond",
                "syncWanted", "wanted", "writeKey"), names(boot.get("Rule")), shard::toString);
        assertEquals(List.of("both", "later", "put", "synced", "vetoed"), names(boot.get("Decision")), shard::toString);
        // The body of a method that only evicts stays with its test.
        assertEquals(null, boot.get("Body"), shard::toString);
        assertUses(shard, "DecisionSecondRecorded", List.of("Rule"), List.of("Decision", "Body"));
    }

    /**
     * A reactive result is made when somebody subscribes, and a future of the project is not asked anything. The reason
     * names the operation of Spring, the cached method, and what it returned.
     */
    @Test
    void aResultOfACacheThatIsMadeLaterAndCannotBeFollowedIsUncertain() throws Exception {
        Map<String, Object> shard = recordAny(List.of(), "StreamRecorded");

        String operation = "The operation CACHED_METHOD org.springframework.cache.interceptor.CacheAspectSupport"
                + ".invokeOperation, for the cached method Streams.";
        String rest = ", whose value may be made after the method has returned: the recorder cannot follow that";
        assertEquals(List.of(
                operation + "own, returned a java.util.concurrent.Future of the class OwnFuture" + rest,
                operation + "reactive, returned a org.reactivestreams.Publisher of the class "
                        + "reactor.core.publisher.MonoSupplier" + rest), strings(shard.get("uncertain")));
    }

    private static List<String> names(List<String> methods) {
        return methods == null ? List.of() : methods.stream().map(method -> method.substring(0, method.indexOf(40))).toList();
    }

    /**
     * Another agent may load a class of a framework before the recorder starts, as an agent for metrics or for mocks
     * does. The recorder gives such a class its calls too.
     */
    @Test
    void anOperationOfAClassThatAnEarlierAgentLoadedIsObserved() throws Exception {
        Map<String, Object> shard = record(List.of("-javaagent:" + earlierAgent()), "CacheFirstRecorded",
                "CacheSecondRecorded");

        assertTrue(members(shard, "boot").get("Price").contains("get()Ljava/lang/String;"), shard::toString);
        assertUses(shard, "CacheSecondRecorded", List.of("OwnShelf", "Used"), List.of("Price", "Chosen"));
    }

    /** An agent that loads the cache aspect of Spring. Compiled here, because every class of these tests is recorded. */
    private Path earlierAgent() throws Exception {
        Path source = Files.writeString(directory.resolve("Earlier.java"), """
                public class Earlier {
                    public static void premain(String arguments) throws Exception {
                        Class.forName("org.springframework.cache.interceptor.CacheAspectSupport", false,
                                ClassLoader.getSystemClassLoader());
                    }
                }
                """);
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", directory.toString(),
                source.toString()));
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Premain-Class", "Earlier");
        Path jar = directory.resolve("earlier.jar");
        try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            out.putNextEntry(new ZipEntry("Earlier.class"));
            out.write(Files.readAllBytes(directory.resolve("Earlier.class")));
            out.closeEntry();
        }
        return jar;
    }

    /** A scope that outlives a test class keeps its beans for the next one. */
    @Test
    void aBeanOfAScopeThatOutlivesTheTestClassBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "ScopeFirstRecorded", "ScopeSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>()V", "discount()Ljava/lang/StringBuilder;",
                "scopes()Lorg/springframework/beans/factory/config/CustomScopeConfigurer;"),
                boot.get("ScopeConfiguration"), shard::toString);
        assertEquals(List.of("discount()Ljava/lang/String;"), boot.get("Chosen"), shard::toString);
        assertEquals(null, boot.get("Used"), shard::toString);
        assertUses(shard, "ScopeSecondRecorded", List.of("ScopeConfiguration", "Used"), List.of("Chosen"));
    }

    /** A conversion service in a static field: no context is involved, and it still keeps its choice. */
    @Test
    void theChoiceOfAConverterBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "ConverterFirstRecorded", "ConverterSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        // The other method is a callback, in a test class that uses something that is kept.
        assertEquals(List.of("getConvertibleTypes()Ljava/util/Set;", "matches(Lorg/springframework/core/convert/"
                + "TypeDescriptor;Lorg/springframework/core/convert/TypeDescriptor;)Z"), boot.get("OwnConverter"),
                shard::toString);
        assertEquals(List.of("converter()Z"), boot.get("Chosen"), shard::toString);
        assertEquals(null, boot.get("PlainConverter"), shard::toString);
        assertEquals(null, boot.get("Used"), shard::toString);
        assertUses(shard, "ConverterSecondRecorded", List.of("PlainConverter", "Used"),
                List.of("OwnConverter", "Chosen"));
        assertEquals(List.of("ConverterFirstRecorded"), strings(shard.get("contextTests")));
    }

    /**
     * The second test class is the first one that finds the context in the cache, so Spring publishes an event more for
     * it, and asks the listener about that one. The third test class gets all answers from the context.
     */
    @Test
    void theChoiceOfTheListenersOfAnEventBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "ListenerFirstRecorded", "ListenerSecondRecorded",
                "ListenerThirdRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>()V", "supportsEventType(Ljava/lang/Class;)Z"), boot.get("OwnListener"),
                shard::toString);
        assertEquals(List.of("listener()Z"), boot.get("Chosen"), shard::toString);
        assertEquals(List.of("<init>()V"), boot.get("PlainListener"), shard::toString);
        assertEquals(null, boot.get("Used"), shard::toString);
        assertUses(shard, "ListenerSecondRecorded", List.of("PlainListener", "Used"), List.of("Chosen"));
        assertUses(shard, "ListenerThirdRecorded", List.of("PlainListener", "Used"), List.of("OwnListener", "Chosen"));
    }

    @Test
    void theLateInitializationOfAServletAndAFilterBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "ServletFirstRecorded", "ServletSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>()V", "init()V"), boot.get("OwnServlet"), shard::toString);
        assertEquals(List.of("<init>()V", "init(Ljakarta/servlet/FilterConfig;)V"), boot.get("OwnFilter"),
                shard::toString);
        assertEquals(List.of("filter()Ljava/lang/String;", "servlet()Ljava/lang/String;"), boot.get("Chosen"),
                shard::toString);
        assertEquals(null, boot.get("Used"), shard::toString);
        assertUses(shard, "ServletSecondRecorded", List.of("OwnFilter", "Used"), List.of("OwnServlet", "Chosen"));
    }

    /** Jackson makes the serializer and the deserializer of a type once. Writing and reading run each time. */
    @Test
    void theConstructionOfASerializerBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "JsonFirstRecorded", "JsonSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>()V"), boot.get("OwnSerializer"), shard::toString);
        assertEquals(List.of("<init>()V"), boot.get("OwnDeserializer"), shard::toString);
        assertEquals(List.of("deserializer()I", "serializer()I"), boot.get("Chosen"), shard::toString);
        assertEquals(null, boot.get("Used"), shard::toString);
        assertUses(shard, "JsonSecondRecorded", List.of("OwnDeserializer", "OwnSerializer", "Used"), List.of("Chosen"));
    }

    /**
     * Jackson asks project code also after it has made a serializer: the resolver of the type ids of a base type is
     * made and initialized then, and a serializer says which serializer to use for a property. It keeps both answers.
     */
    @Test
    void whatJacksonAsksAfterItHasMadeASerializerBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "ContextualFirstRecorded", "ContextualSecondRecorded",
                "ContextualThirdRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("forProperty", "readIds", "writtenIds"), names(boot.get("Json")),
                shard::toString);
        assertUses(shard, "ContextualThirdRecorded", List.of("SentIds", "ScaledSerializer"), List.of("Json"));
    }

    /** A JdbcTemplate and a TransactionTemplate pass on what their callbacks return, for every call, and keep nothing. */
    @Test
    void whatAJdbcTemplateAndATransactionTemplateAskStaysWithTheTests() throws Exception {
        Map<String, Object> shard = record(List.of(), "JdbcFirstRecorded", "JdbcSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of(), Stream.of("OwnRows", "OwnExtractor", "OwnWork", "Each").filter(boot::containsKey).toList(),
                shard::toString);
        assertUses(shard, "JdbcSecondRecorded", List.of("OwnRows", "OwnExtractor", "OwnWork", "Each"), List.of());
    }

    /** Spring MVC asks its message converters for every request. Only what a resolver asks when it is made is kept. */
    @Test
    void whatSpringAsksAMessageConverterForARequestStaysWithTheTests() throws Exception {
        Map<String, Object> shard = record(List.of(), "NotesFirstRecorded", "NotesSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(null, boot.get("Each"), shard::toString);
        assertTrue(names(boot.get("OwnNotes")).contains("<init>") && !names(boot.get("OwnNotes")).contains("readInternal"),
                shard::toString);
        assertUses(shard, "NotesSecondRecorded", List.of("OwnNotes", "Notes", "Each"), List.of());
    }

    /** Jackson 2 makes the deserializer of a type once, like Jackson 3. Reading runs each time. */
    @Test
    void theConstructionOfADeserializerOfJackson2BelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "OldFirstRecorded", "OldSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>()V"), boot.get("OldDeserializer"), shard::toString);
        assertEquals(null, boot.get("Each"), shard::toString);
        assertUses(shard, "OldSecondRecorded", List.of("OldDeserializer", "Each"), List.of());
    }

    /**
     * Spring shows the definition of a bean to its post processors when it first creates the bean, also for a bean
     * that is made for every caller. The method has no result, so it is no callback.
     */
    @Test
    void whatAPostProcessorDoesToTheDefinitionOfABeanBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "MergedFirstRecorded", "MergedSecondRecorded");

        assertEquals(List.of("merged"), names(members(shard, "boot").get("Once")), shard::toString);
        assertUses(shard, "MergedSecondRecorded", List.of("MergingConfiguration"), List.of("Once", "OwnMerging"));
    }

    /** A conversion service that no context has: the factory of a printer is asked once, inside of a conversion. */
    @Test
    void theFactoryOfAPrinterForAnAnnotationBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "FormatFirstRecorded", "FormatSecondRecorded");

        assertEquals(List.of("printer"), names(members(shard, "boot").get("Once")), shard::toString);
        assertUses(shard, "FormatSecondRecorded", List.of("MaskedFactory"), List.of("Once"));
    }

    /**
     * A method that overrides one of a library and returns a value: the library may keep the result. In a test class
     * that uses something that is kept, it belongs to the boot set; an interface of the JDK does not count.
     */
    @Test
    void aCallbackOfAnUnknownLibraryBelongsToTheBootSetOfTheTestClassesThatUseAContext() throws Exception {
        Map<String, Object> shard = record(List.of(), "CallbackAloneRecorded", "CallbackFirstRecorded",
                "CallbackSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        String generate = "generate(Ljava/lang/Object;Ljava/lang/reflect/Method;[Ljava/lang/Object;)Ljava/lang/Object;";
        assertEquals(List.of("<init>()V", generate), boot.get("OwnKeys"), shard::toString);
        assertEquals(List.of("key()Ljava/lang/String;"), boot.get("Chosen"), shard::toString);
        assertEquals(List.of(generate), boot.get("FailingKeys"), shard::toString);
        assertEquals(null, boot.get("LoneKeys"), shard::toString);
        assertEquals(null, boot.get("ByLength"), shard::toString);
        // Also what follows a callback that threw.
        assertEquals(null, boot.get("Used"), shard::toString);
        assertUses(shard, "CallbackSecondRecorded", List.of("Memo", "Used"), List.of("OwnKeys", "Chosen"));
        assertUses(shard, "CallbackAloneRecorded", List.of("LoneKeys", "Used"), List.of());
        assertEquals(List.of("CallbackFirstRecorded", "CallbackSecondRecorded"), strings(shard.get("contextTests")));
    }

    /**
     * A context in a static field: the classes after the first one start nothing and open no window, and the library
     * still keeps for the third class what the second one answered.
     */
    @Test
    void aCallbackInAClassThatOnlyReadsASharedContextBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "MemoStartRecorded", "MemoFirstRecorded", "MemoSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>()V", "generate(Ljava/lang/Object;Ljava/lang/reflect/Method;[Ljava/lang/Object;)"
                + "Ljava/lang/Object;"), boot.get("OwnKeys"), shard::toString);
        assertEquals(List.of("key()Ljava/lang/String;"), boot.get("Chosen"), shard::toString);
        assertUses(shard, "MemoSecondRecorded", List.of("Memo"), List.of("OwnKeys", "Chosen"));
        assertEquals(List.of("MemoFirstRecorded", "MemoSecondRecorded", "MemoStartRecorded"),
                strings(shard.get("contextTests")));
    }

    /**
     * A library that keeps a future keeps the value that the future gets later. Caffeine asks its loader once and
     * hands the future to every later caller, so what completes it belongs to the boot set as well.
     */
    @Test
    void whatCompletesAFutureThatACallbackReturnedBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "LoaderFirstRecorded", "LoaderSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("completed", "loaded"), names(boot.get("Later")), shard::toString);
        assertTrue(names(boot.get("PendingLoader")).contains("run"), shard::toString);
        assertUses(shard, "LoaderSecondRecorded", List.of(), List.of("Later", "OwnLoader", "PendingLoader"));
    }

    /** Non-blocking warmup during boot completes while a plain unit test without a context is running. */
    @Test
    void whatCompletesAFutureStartedAtBootDuringAPlainTestBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "BootWarmFirstRecorded", "BootWarmPlainRecorded",
                "BootWarmSecondRecorded");

        assertEquals(List.of("bootWarmed"), names(members(shard, "boot").get("Later")), shard::toString);
        assertUses(shard, "BootWarmSecondRecorded", List.of(), List.of("Later", "BootWarmLoader"));
    }

    /** A future returned by a callback of a context user completes while a plain unit test without a context is running. */
    @Test
    void whatCompletesAFutureStartedByAContextUserDuringAPlainTestBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "LazyWarmFirstRecorded", "LazyWarmPlainRecorded",
                "LazyWarmSecondRecorded");

        assertEquals(List.of("lazyWarmed"), names(members(shard, "boot").get("Later")), shard::toString);
        assertUses(shard, "LazyWarmSecondRecorded", List.of(), List.of("Later", "LazyWarmLoader"));
    }

    /** Precision control: a future that completes inside its own plain test without any context user stays scoped. */
    @Test
    void whatCompletesAFutureInAPlainTestStaysWithThatTest() throws Exception {
        Map<String, Object> shard = record(List.of(), "PlainFutureRecorded");

        assertEquals(Map.of(), members(shard, "boot"), shard::toString);
        assertEquals(List.of(), strings(shard.get("contextTests")), shard::toString);
        assertUses(shard, "PlainFutureRecorded", List.of("Later", "PlainFutureLoader"), List.of());
    }

    /** A result of a callback that the recorder cannot follow: the message names the callback and the class. */
    @Test
    void aCallbackWhoseResultCannotBeFollowedIsUncertainWhereSomethingIsKept() throws Exception {
        List<String> uncertain = strings(recordAny(List.of(), "LazyKeptRecorded").get("uncertain"));

        assertEquals(List.of("The callback LazyKeys.generate returned a org.reactivestreams.Publisher of the class "
                + "reactor.core.publisher.MonoSupplier, whose value may be made after the method has returned: the "
                + "recorder cannot follow that. If its library asks the method each time and keeps nothing, name the "
                + "contract as a.b.Type.method in testGate.policy.perCallCallbacks"), uncertain);
    }

    /** The same callback in a test class that uses nothing that is kept: the library ends with the class. */
    @Test
    void aCallbackWhoseResultCannotBeFollowedIsNoProblemWhereNothingIsKept() throws Exception {
        Map<String, Object> shard = record(List.of(), "LazyAloneRecorded");

        assertEquals(Map.of(), members(shard, "boot"), shard::toString);
    }

    /** An ordinary method that runs on another thread: nothing keeps its future. */
    @Test
    void anAsynchronousMethodStaysWithTheTests() throws Exception {
        Map<String, Object> shard = record(List.of(), "MailerFirstRecorded", "MailerSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(null, boot.get("Later"), shard::toString);
        assertEquals(List.of("<init>"), names(boot.get("Mailer")), shard::toString);
        assertUses(shard, "MailerSecondRecorded", List.of("Later", "Mailer"), List.of());
    }

    /** Ordinary controllers that return a future or a reactive type: Spring MVC keeps neither. */
    @Test
    void controllersWhoseResultsAreMadeLaterStayWithTheTests() throws Exception {
        Map<String, Object> shard = record(List.of(), "LaterFirstRecorded", "LaterSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(null, boot.get("Later"), shard::toString);
        assertEquals(List.of("<init>"), names(boot.get("LaterController")), shard::toString);
        assertUses(shard, "LaterSecondRecorded", List.of("Later", "LaterController"), List.of());
    }

    /**
     * Spring asks the filter of a WebClient, and the filter, the handler, and the exception handler of a reactive
     * server, for every exchange, and a functional endpoint and its filter for every request. What they return is a
     * publisher, and the recording stays certain.
     */
    @Test
    void whatSpringAsksAReactiveContractForAnExchangeStaysWithTheTests() throws Exception {
        Map<String, Object> shard = record(List.of(), "ReactiveFirstRecorded", "ReactiveSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(null, boot.get("Later"), shard::toString);
        for (String contract : List.of("Stamp", "Tag", "Answer", "Recovery", "Routed", "Around")) {
            assertEquals(List.of("<init>"), names(boot.get(contract)), contract + " in " + shard);
        }
        assertUses(shard, "ReactiveSecondRecorded",
                List.of("Later", "Stamp", "Tag", "Answer", "Recovery", "Routed", "Around"), List.of());
    }

    /**
     * WebFlux argument resolution, ResponseEntityExceptionHandler advice, reactive decoders, and reactive transaction
     * callbacks run per exchange and keep no publisher; only parameter support and codec capability checks stay in boot.
     */
    @Test
    void webFluxArgumentResolverExceptionAdviceDecoderAndReactiveTxStayWithTheTests() throws Exception {
        Map<String, Object> shard = record(List.of(), "WebFluxContractsFirstRecorded",
                "WebFluxContractsSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("badgeSupported"), names(boot.get("Later")), shard::toString);
        assertEquals(List.of("<init>", "supportsParameter"), names(boot.get("BadgeResolver")), shard::toString);
        assertEquals(List.of("<init>"), names(boot.get("GlobalReactiveErrors")), shard::toString);
        assertTrue(names(boot.get("TicketDecoder")).contains("canDecode"), shard::toString);
        assertFalse(names(boot.get("TicketDecoder")).contains("decode"), shard::toString);
        assertFalse(names(boot.get("TicketDecoder")).contains("decodeToMono"), shard::toString);
        assertEquals(null, boot.get("ReactiveTxWork"), shard::toString);
        assertUses(shard, "WebFluxContractsSecondRecorded",
                List.of("Later", "BadgeResolver", "GlobalReactiveErrors", "TicketDecoder", "ReactiveTxWork"), List.of());
    }

    /**
     * A reactive application with Spring Security and its own class for each contract: the users, the paths that are
     * guarded, who may pass, the sign-in with a token and what follows it, the store of the security context, and the
     * sign-out. Spring Security asks all of them for an exchange, so the recording is certain, the boot set has only
     * their constructors, and the second test class enters them again.
     */
    @Test
    void whatSpringSecurityAsksAReactiveApplicationForAnExchangeStaysWithTheTests() throws Exception {
        Map<String, Object> shard = record(List.of(), "SecuredFirstRecorded", "SecuredSecondRecorded");

        List<String> contracts = List.of("Accounts", "ApiPaths", "OwnersOnly", "PlainEntryPoint", "PlainDenied",
                "HeaderToken", "TokenManager", "Welcome", "Rejected", "Contexts", "Farewell", "SignedOut");
        Map<String, List<String>> boot = members(shard, "boot");
        for (String contract : contracts) {
            assertEquals(List.of("<init>"), names(boot.get(contract)), contract + " in " + shard);
        }
        assertEquals(List.of("<init>"), names(boot.get("SecuredController")), shard::toString);
        assertUses(shard, "SecuredFirstRecorded", contracts, List.of());
        assertUses(shard, "SecuredSecondRecorded", contracts, List.of());
    }

    /**
     * A known limit, written down here: a cache that the project writes by hand around a contract of the list. The
     * second test class gets the users from the cache and never enters the class that knows them, and the recorder
     * has no window for a contract that is asked each time. Only the graph of the engine can lead from the cache to
     * that class, and it does so where the code of the cache, or of what makes it, names the class.
     */
    @Test
    void aCacheThatTheProjectWritesAroundAContractThatIsAskedEachTimeIsNotSeen() throws Exception {
        Map<String, Object> shard = record(List.of(), "KnownAccountsFirstRecorded", "KnownAccountsSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>"), names(boot.get("Accounts")), shard::toString);
        assertEquals(List.of("<init>"), names(boot.get("KnownAccounts")), shard::toString);
        assertUses(shard, "KnownAccountsFirstRecorded", List.of("Accounts", "KnownAccounts"), List.of());
        assertUses(shard, "KnownAccountsSecondRecorded", List.of("KnownAccounts"), List.of("Accounts"));
    }

    /** A context keeps a bean that is a future, and with it the value that the future gets after the boot. */
    @Test
    void whatCompletesAFutureThatIsABeanBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "PromisedFirstRecorded", "PromisedSecondRecorded");

        assertEquals(List.of("promised"), names(members(shard, "boot").get("Later")), shard::toString);
        assertUses(shard, "PromisedSecondRecorded", List.of(), List.of("Later"));
    }

    /** A bean that is a publisher cannot be followed. The reason names the operation of Spring and the bean. */
    @Test
    void aBeanWhoseValueCannotBeFollowedIsUncertain() throws Exception {
        assertEquals(List.of("The operation SINGLETON org.springframework.beans.factory.support"
                + ".DefaultSingletonBeanRegistry.getSingleton, for the bean remembered, returned a "
                + "org.reactivestreams.Publisher of the class reactor.core.publisher.MonoCacheTime, whose value may be "
                + "made after the method has returned: the recorder cannot follow that"),
                strings(recordAny(List.of(), "RememberedRecorded").get("uncertain")));
    }

    /**
     * Nothing says who reads a bean factory that a test made, did not destroy, and left in a static field. So the test
     * classes after it count as its users, and their callbacks are in the boot set.
     */
    @Test
    void aBeanFactoryThatATestLeavesMakesTheLaterTestClassesItsUsers() throws Exception {
        Map<String, Object> shard = record(List.of(), "LeftFactoryRecorded", "AfterFactoryRecorded");

        assertEquals(List.of("AfterFactoryRecorded", "LeftFactoryRecorded"), strings(shard.get("contextTests")));
        assertTrue(names(members(shard, "boot").get("PlainKeys")).contains("generate"), shard::toString);
    }

    /**
     * The same in a field of a test instance that lives as long as its class, and in a local variable: when the next
     * test class starts, nothing reaches the bean factory any more, so nobody can read it.
     */
    @Test
    void aBeanFactoryThatNothingReachesAfterItsTestClassHasNoOtherUsers() throws Exception {
        Map<String, Object> shard = record(List.of(), "OwnFactoryRecorded", "AfterFactoryRecorded");

        assertEquals(List.of(), strings(shard.get("contextTests")), shard::toString);
        assertEquals(Map.of(), members(shard, "boot"), shard::toString);
        assertUses(shard, "OwnFactoryRecorded", List.of("LeftBean"), List.of());
        assertUses(shard, "AfterFactoryRecorded", List.of("PlainKeys"), List.of("LeftBean"));
    }

    /** Nothing reaches the bean factory, but a static field has a bean that it made. */
    @Test
    void aBeanThatOutlivesItsBeanFactoryBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "LeftBeanRecorded", "AfterFactoryRecorded");

        assertEquals(List.of("AfterFactoryRecorded", "LeftBeanRecorded"), strings(shard.get("contextTests")));
        assertEquals(List.of("<init>()V"), members(shard, "boot").get("LeftBean"), shard::toString);
    }

    /**
     * Nothing reaches the context or the application, but a static field has a bean that a listener of the refresh, and
     * a runner of the application, have configured after its creation.
     */
    @Test
    void whatAContextDidToABeanThatOutlivesItBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "LeftSettingRecorded", "AfterFactoryRecorded");

        assertEquals(List.of("AfterFactoryRecorded", "LeftSettingRecorded"), strings(shard.get("contextTests")));
        assertEquals(List.of("refreshed"), names(members(shard, "boot").get("Settled")), shard::toString);
    }

    @Test
    void whatAnApplicationDidToABeanThatOutlivesItBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "LeftApplicationSettingRecorded", "AfterFactoryRecorded");

        assertEquals(List.of("ran", "refreshed"), names(members(shard, "boot").get("Settled")), shard::toString);
    }

    /** The same context, but the bean is in a local variable too: nothing is left. */
    @Test
    void aContextOfWhichNothingIsReachedHasNoOtherUsers() throws Exception {
        Map<String, Object> shard = record(List.of(), "DroppedSettingRecorded", "AfterFactoryRecorded");

        assertEquals(List.of(), strings(shard.get("contextTests")).stream().filter("AfterFactoryRecorded"::equals)
                .toList(), shard::toString);
        assertUses(shard, "DroppedSettingRecorded", List.of("Setting", "Settled"), List.of());
        assertEquals(null, members(shard, "boot").get("Settled"), shard::toString);
    }

    /**
     * Spring reads its table of SQL error codes with a bean factory that it drops, and keeps the codes in a static
     * field. That happens in the first test class that meets an error of a database, and has nothing to do with the
     * project.
     */
    @Test
    void theErrorCodesOfSpringJdbcMakeNoUsers() throws Exception {
        Map<String, Object> shard = record(List.of(), "ErrorCodesRecorded", "AfterFactoryRecorded");

        assertEquals(List.of(), strings(shard.get("contextTests")), shard::toString);
        assertEquals(Map.of(), members(shard, "boot"), shard::toString);
    }

    @Test
    void theErrorCodesMakeNoUsersIfCodeOfTheProjectRunsMeanwhile() throws Exception {
        Map<String, Object> shard = record(List.of(), "ErrorCodesWithOwnCodeRecorded", "AfterFactoryRecorded");

        assertEquals(List.of(), strings(shard.get("contextTests")), shard::toString);
        assertEquals(Map.of(), members(shard, "boot"), shard::toString);
        assertUses(shard, "ErrorCodesWithOwnCodeRecorded", List.of("CountedLog"), List.of());
    }

    /** The translator stays in the JVM, but the factory that read the table has ended, and it computed nothing. */
    @Test
    void aTranslatorInATableOfTheProjectMakesNoUsers() throws Exception {
        Path resources = Files.createDirectories(directory.resolve("resources"));
        Files.writeString(resources.resolve("sql-error-codes.xml"), """
                <beans xmlns="http://www.springframework.org/schema/beans"
                       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                       xsi:schemaLocation="http://www.springframework.org/schema/beans
                               https://www.springframework.org/schema/beans/spring-beans.xsd">
                    <bean id="Own" class="org.springframework.jdbc.support.SQLErrorCodes">
                        <property name="customSqlExceptionTranslatorClass" value="%s.OwnTranslator"/>
                    </bean>
                </beans>
                """.formatted(RunRecorded.class.getPackageName()));
        Map<String, Object> shard = record(List.of("-Xbootclasspath/a:" + resources), "OwnTranslatorRecorded",
                "AfterFactoryRecorded", "OwnTranslatorAgainRecorded");

        assertEquals(List.of("OwnTranslatorRecorded"), strings(shard.get("contextTests")), shard::toString);
        assertTrue(members(shard, "boot").get("OwnTranslator").contains("<init>()V"), shard::toString);
        assertUses(shard, "OwnTranslatorAgainRecorded", List.of("OwnTranslator"), List.of());
    }

    @Test
    void errorCodesFromATableOfTheProjectBelongToTheBootSet() throws Exception {
        Path resources = Files.createDirectories(directory.resolve("resources"));
        Files.writeString(resources.resolve("sql-error-codes.xml"), """
                <beans xmlns="http://www.springframework.org/schema/beans"
                       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                       xsi:schemaLocation="http://www.springframework.org/schema/beans
                               https://www.springframework.org/schema/beans/spring-beans.xsd">
                    <bean id="Own" class="%s.ErrorCodesOfTheProjectRecorded" factory-method="create"/>
                </beans>
                """.formatted(RunRecorded.class.getPackageName()));
        Map<String, Object> shard = record(List.of("-Xbootclasspath/a:" + resources), "ErrorCodesOfTheProjectRecorded",
                "AfterFactoryRecorded");

        assertTrue(strings(shard.get("contextTests")).contains("AfterFactoryRecorded"), shard::toString);
        assertNotNull(members(shard, "boot").get("LeftBean"), shard::toString);
    }

    /** Only the table that Spring reads for itself is data of Spring. */
    @Test
    void errorCodesThatTheProjectMakesBelongToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "OwnErrorCodesRecorded", "AfterFactoryRecorded");

        assertTrue(strings(shard.get("contextTests")).contains("AfterFactoryRecorded"), shard::toString);
        assertNotNull(members(shard, "boot").get("LeftBean"), shard::toString);
    }

    /** Hibernate Validator makes and initializes the validator of a constraint once. It asks it each time. */
    @Test
    void theCreationOfAConstraintValidatorBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "ValidatorFirstRecorded", "ValidatorSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>()V", "initialize(LBrief;)V",
                "initialize(Ljava/lang/annotation/Annotation;)V"), boot.get("OwnValidator"), shard::toString);
        assertEquals(List.of("limit()I"), boot.get("Chosen"), shard::toString);
        assertEquals(null, boot.get("Used"), shard::toString);
        assertEquals(null, boot.get("Label"), shard::toString);
        assertUses(shard, "ValidatorSecondRecorded", List.of("Label", "OwnValidator", "Used"), List.of("Chosen"));
    }

    /** A bean factory makes an object by class for a caller that keeps it. */
    @Test
    void whatABeanFactoryCreatesForACallerBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "CreatedFirstRecorded", "CreatedSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("<init>()V"), boot.get("Tool"), shard::toString);
        assertEquals(List.of("tool()Ljava/lang/String;"), boot.get("Chosen"), shard::toString);
        assertEquals(null, boot.get("Used"), shard::toString);
        assertUses(shard, "CreatedSecondRecorded", List.of("Tool", "Used", "Workshop"), List.of("Chosen"));
    }

    /** A proxy in a static field: no context is involved. The advice itself runs for each call. */
    @Test
    void theChoiceOfTheAdviceOfAMethodBelongsToTheBootSet() throws Exception {
        Map<String, Object> shard = record(List.of(), "AdviceFirstRecorded", "AdviceSecondRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("matches(Ljava/lang/reflect/Method;Ljava/lang/Class;)Z"), boot.get("OwnPointcut"),
                shard::toString);
        assertEquals(List.of("advised()Z"), boot.get("Chosen"), shard::toString);
        assertEquals(null, boot.get("OwnAdvice"), shard::toString);
        assertEquals(null, boot.get("PlainGreeter"), shard::toString);
        assertEquals(null, boot.get("Used"), shard::toString);
        assertUses(shard, "AdviceSecondRecorded", List.of("OwnAdvice", "PlainGreeter", "Used"),
                List.of("OwnPointcut", "Chosen"));
    }

    /** The price of asking: what the factory bean does for the answer is in the boot set, what it makes is not. */
    @Test
    void aFactoryBeanForEveryCallerIsAskedBeforeSpringKnowsThatItKeepsNothing() throws Exception {
        Map<String, Object> shard = record(List.of(), "AskedPieceRecorded");

        Map<String, List<String>> boot = members(shard, "boot");
        assertEquals(List.of("isSingleton()Z"), boot.get("AskedPieceFactory"), shard::toString);
        assertEquals(List.of("asked()Ljava/lang/String;"), boot.get("Chosen"), shard::toString);
        assertEquals(null, boot.get("Used"), shard::toString);
        assertUses(shard, "AskedPieceRecorded", List.of("AskedPieceFactory", "Chosen", "Used"), List.of());
    }

    private static void assertUses(Map<String, Object> shard, String test, List<String> with, List<String> without) {
        List<String> used = members(shard, "tests").get(test);
        assertTrue(used.containsAll(with) && without.stream().noneMatch(used::contains),
                () -> test + " must use " + with + " and not " + without + ": " + shard);
    }

    private static final List<String> NEVER_PAUSE = List.of("-Dspring.test.context.cache.pause=never");

    private static void assertMade(Map<String, Object> shard, String... methods) {
        List<String> made = members(shard, "boot").getOrDefault("Made", List.of());
        for (String method : methods) {
            assertTrue(made.contains(method + "()Ljava/lang/String;"), () -> method + " is not in the boot set: " + shard);
        }
    }

    private Map<String, Object> record(List<String> options, String... classes) throws Exception {
        Map<String, Object> shard = recordAny(options, classes);
        assertEquals(List.of(), shard.get("uncertain"));
        return shard;
    }

    private Map<String, Object> recordAny(List<String> options, String... classes) throws Exception {
        Path agent = Path.of(TestGateRecorder.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path fixtures = Path.of(RunRecorded.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path list = Files.writeString(directory.resolve("classes.txt"), fixtures + "\n");
        Path shards = directory.resolve("shards");
        Path log = directory.resolve("output.txt");
        // The class path is too long for a command line on Windows.
        Path arguments = Files.writeString(directory.resolve("arguments"),
                "-cp \"" + System.getProperty("java.class.path").replace("\\", "\\\\") + "\"");

        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "@" + arguments));
        // Another agent of the options starts before the recorder.
        options.stream().filter(option -> option.startsWith("-javaagent:")).forEach(command::add);
        command.addAll(List.of("-javaagent:" + agent, "-Dtestgate.record=true", "-Dtestgate.task=:test",
                "-Dtestgate.shards=" + shards, "-Dtestgate.classes=" + list));
        options.stream().filter(option -> !option.startsWith("-javaagent:")).forEach(command::add);
        command.add(RunRecorded.class.getName());
        command.addAll(List.of(classes));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        assertTrue(process.waitFor(2, TimeUnit.MINUTES), "The recorded JVM did not finish");
        String output = Files.readString(log);
        assertEquals(0, process.exitValue(), output);
        assertTrue(output.contains("all passed"), output);

        List<Path> files;
        try (Stream<Path> entries = Files.list(shards)) {
            files = entries.toList();
        }
        assertEquals(1, files.size(), files.toString());
        // Core, with its own parser, is not on this class path.
        Map<String, Object> shard = new BasicJsonParser().parseMap(Files.readString(files.get(0)));
        assertEquals("true", shard.get("complete").toString());
        return shard;
    }

    private static void assertStatistics(Map<String, Object> shard, int boots, int evictions) {
        Map<?, ?> stats = (Map<?, ?>) shard.get("stats");
        assertEquals(List.of(boots + " boots", evictions + " evictions"),
                List.of(stats.get("boots") + " boots", stats.get("evictions") + " evictions"));
    }

    /** Without the main class, which runs outside of all test classes. */
    private static Map<String, List<String>> members(Map<String, Object> shard, String name) {
        Map<String, List<String>> result = new TreeMap<>();
        ((Map<?, ?>) shard.get(name)).forEach((key, value) -> result.put(simple(key.toString()),
                strings(value).stream().filter(item -> !item.equals("RunRecorded")).toList()));
        result.remove("RunRecorded");
        return result;
    }

    private static List<String> strings(Object value) {
        return ((List<?>) value).stream().map(item -> simple(item.toString())).toList();
    }

    private static String simple(String text) {
        return text.replace(PACKAGE.replace('.', '/') + "/", "").replace(PACKAGE + ".", "");
    }
}
