package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartFactoryBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.annotation.Scope;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.test.context.BootstrapWith;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestContextManager;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.junit.jupiter.SpringExtension;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.support.AnnotationConfigContextLoader;
import org.springframework.test.context.support.DependencyInjectionTestExecutionListener;

/** Stands for the code that makes something. Each method is entered once, by whoever makes it. */
class Made {

    static String slow() {
        return "slow";
    }

    static String asked() {
        return "asked";
    }

    static String child() {
        return "child";
    }

    static String paused() {
        return "paused";
    }

    static String piece() {
        return "piece";
    }

    static String each() {
        return "each";
    }

    static String processed() {
        return "processed";
    }

    static String shared() {
        return "shared";
    }

    static String background() {
        return "background";
    }

    static String typed() {
        return "typed";
    }

    static String single() {
        return "single";
    }

    static String early() {
        return "early";
    }

    static String supplied() {
        return "supplied";
    }

    static String plain() {
        return "plain";
    }

    static String held() {
        return "held";
    }

    static String smart() {
        return "smart";
    }

    static String session() {
        return "session";
    }

    static String after() {
        return "after";
    }

    static String ran() {
        return "ran";
    }

    static String cached() {
        return "cached";
    }
}

class Nothing {
}

/** Lets a creation wait in the middle, so that a test decides what happens meanwhile. */
final class Gate {

    static final CountDownLatch ENTERED = new CountDownLatch(1);
    static final CountDownLatch OPEN = new CountDownLatch(1);
    static volatile ApplicationContext context;
    static volatile CompletableFuture<Object> work;

    private Gate() {
    }

    static void pass() {
        ENTERED.countDown();
        await(OPEN);
    }

    /** Asks another thread for the slow bean, and returns when its creation waits at the gate. */
    static void startSlowBean() {
        work = CompletableFuture.supplyAsync(() -> context.getBean("slow"));
        await(ENTERED);
    }

    static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(30, TimeUnit.SECONDS), "Nobody came");
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}

@Configuration(proxyBeanMethods = false)
class SlowConfiguration {

    @Bean
    @Lazy
    StringBuilder slow() {
        Gate.pass();
        return new StringBuilder(Made.slow());
    }
}

/** While this context boots, another thread begins to create the slow bean of the other one. */
@Configuration(proxyBeanMethods = false)
class StartingConfiguration {

    @Bean
    Object starter() {
        Gate.startSlowBean();
        return new Object();
    }
}

@SpringJUnitConfig(SlowConfiguration.class)
class SlowFirstRecorded {

    @ContextConfiguration(classes = StartingConfiguration.class)
    static class Other {
    }

    @Autowired
    ApplicationContext context;

    @Test
    void test() throws Exception {
        Gate.context = context;
        new TestContextManager(Other.class).getTestContext().getApplicationContext();
        Gate.OPEN.countDown();
        assertEquals("slow", Gate.work.get(30, TimeUnit.SECONDS).toString());
    }
}

@SpringJUnitConfig(SlowConfiguration.class)
class SlowSecondRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertEquals("slow", context.getBean("slow").toString());
    }
}

@SpringJUnitConfig(SlowConfiguration.class)
class SlowBootRecorded {

    @Test
    void test() {
    }
}

/** The cache has room for one context, so the second load closes the first context while that creates a bean. */
@SpringJUnitConfig(SlowConfiguration.class)
class EvictingRecorded {

    @ContextConfiguration(classes = Nothing.class)
    static class Other {
    }

    @Autowired
    ApplicationContext context;

    @Test
    void test() throws Exception {
        Gate.context = context;
        Gate.startSlowBean();
        // Closing waits for the creation, so somebody else has to open the gate.
        CompletableFuture.runAsync(Gate.OPEN::countDown, CompletableFuture.delayedExecutor(500, TimeUnit.MILLISECONDS));
        new TestContextManager(Other.class).getTestContext().getApplicationContext();
        Gate.work.handle((bean, failure) -> "over").get(30, TimeUnit.SECONDS);
    }
}

/** Does its work when Spring asks what it is. */
class AskedFactory implements FactoryBean<StringBuilder> {

    private StringBuilder product;

    @Override
    public boolean isSingleton() {
        if (product == null) {
            product = new StringBuilder(Made.asked());
        }
        return true;
    }

    @Override
    public StringBuilder getObject() {
        return product;
    }

    @Override
    public Class<?> getObjectType() {
        return StringBuilder.class;
    }
}

@Configuration(proxyBeanMethods = false)
class AskedConfiguration {

    @Bean
    @Lazy
    AskedFactory asked() {
        return new AskedFactory();
    }
}

@SpringJUnitConfig(AskedConfiguration.class)
class AskedFirstRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertEquals("asked", context.getBean("asked").toString());
    }
}

@SpringJUnitConfig(AskedConfiguration.class)
class AskedSecondRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertEquals("asked", context.getBean("asked").toString());
    }
}

/** Does its work when the bean factory asks it something else than its object, as it does to match types. */
class TypedFactory implements FactoryBean<StringBuilder> {

    private StringBuilder product;
    private boolean asked;

    @Override
    public boolean isSingleton() {
        if (!asked) {
            asked = true;
            Made.single();
        }
        return true;
    }

    @Override
    public StringBuilder getObject() {
        return product;
    }

    @Override
    public Class<?> getObjectType() {
        if (product == null) {
            product = new StringBuilder(Made.typed());
        }
        return StringBuilder.class;
    }
}

/** Does its work in the constructor, which runs when the bean factory wants to know the type. */
class EarlyFactory implements FactoryBean<Object> {

    private final String product = Made.early();

    @Override
    public Object getObject() {
        return product;
    }

    @Override
    public Class<?> getObjectType() {
        return String.class;
    }
}

@Configuration(proxyBeanMethods = false)
class TypedConfiguration {

    @Bean
    @Lazy
    TypedFactory typed() {
        return new TypedFactory();
    }
}

@SpringJUnitConfig(TypedConfiguration.class)
class TypedFirstRecorded {

    @Autowired
    GenericApplicationContext context;

    @Test
    void test() {
        context.getBean("&typed");
        assertEquals(1, context.getBeansOfType(CharSequence.class, false, true).size());
        context.registerBean("early", EarlyFactory.class, definition -> definition.setLazyInit(true));
        assertEquals(String.class, context.getType("early"));
    }
}

@SpringJUnitConfig(TypedConfiguration.class)
class TypedSecondRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertEquals("typed", context.getBean("typed").toString());
        assertEquals("early", context.getBean("early"));
    }
}

@Configuration(proxyBeanMethods = false)
class ParentConfiguration {

    /** Like a library that builds a context of its own when it is first used, on a thread of its own. */
    @Bean
    @Lazy
    GenericApplicationContext child(ApplicationContext parent) {
        return CompletableFuture.supplyAsync(() -> {
            GenericApplicationContext child = new GenericApplicationContext(parent);
            child.registerBean("label", StringBuilder.class, () -> new StringBuilder(Made.child()),
                    definition -> definition.setLazyInit(true));
            child.refresh();
            return child;
        }).join();
    }
}

@SpringJUnitConfig(ParentConfiguration.class)
class ChildFirstRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertEquals("child", context.getBean("child", ApplicationContext.class).getBean("label").toString());
    }
}

@SpringJUnitConfig(ParentConfiguration.class)
class ChildSecondRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertEquals("child", context.getBean("child", ApplicationContext.class).getBean("label").toString());
    }
}

class BaseContext extends GenericApplicationContext {
}

/** Names no type of Spring itself. */
class PausingContext extends BaseContext {

    @Override
    public void pause() {
        Made.paused();
        super.pause();
    }
}

class PausingLoader extends AnnotationConfigContextLoader {

    @Override
    protected GenericApplicationContext createContext() {
        return new PausingContext();
    }
}

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = Nothing.class, loader = PausingLoader.class)
class PausedRecorded {

    @Test
    void test() {
    }
}

/** Entered only if the recorder calls a method of the application. */
class Watched {

    static void byTheRecorder() {
    }
}

class WatchedContext extends BaseContext {

    @Override
    public boolean isActive() {
        if (StackWalker.getInstance().walk(frames -> frames.anyMatch(
                frame -> frame.getClassName().equals("com.triumphinteractive.testgate.runtime.ContextLoads")))) {
            Watched.byTheRecorder();
        }
        return super.isActive();
    }
}

class WatchedLoader extends AnnotationConfigContextLoader {

    @Override
    protected GenericApplicationContext createContext() {
        return new WatchedContext();
    }
}

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = Nothing.class, loader = WatchedLoader.class)
class WatchedRecorded {

    @Test
    void test() {
    }
}

/** Has a method of its own with the name of the one that asks factory beans. */
class NamedFactory extends DefaultListableBeanFactory {

    private static final long serialVersionUID = 1L;

    Object getObjectFromFactoryBean(String name) {
        return name;
    }
}

class NamedLoader extends AnnotationConfigContextLoader {

    @Override
    protected GenericApplicationContext createContext() {
        return new GenericApplicationContext(new NamedFactory());
    }
}

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = Nothing.class, loader = NamedLoader.class)
class NamedRecorded {

    @Test
    void test() {
    }
}

class PieceFactory implements FactoryBean<StringBuilder> {

    @Override
    public StringBuilder getObject() {
        return new StringBuilder(Made.piece());
    }

    @Override
    public Class<?> getObjectType() {
        return StringBuilder.class;
    }
}

class EachFactory implements FactoryBean<StringBuilder> {

    @Override
    public boolean isSingleton() {
        return false;
    }

    @Override
    public StringBuilder getObject() {
        return new StringBuilder(Made.each());
    }

    @Override
    public Class<?> getObjectType() {
        return StringBuilder.class;
    }
}

/** Two ways to get a new object from a factory bean for every caller. */
@Configuration(proxyBeanMethods = false)
class PieceConfiguration {

    @Bean
    @Scope("prototype")
    PieceFactory piece() {
        return new PieceFactory();
    }

    @Bean
    EachFactory each() {
        return new EachFactory();
    }
}

@SpringJUnitConfig(PieceConfiguration.class)
class PieceRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertNotSame(context.getBean("piece"), context.getBean("piece"));
        assertNotSame(context.getBean("each"), context.getBean("each"));
    }
}

/** What tests share without the help of Spring. */
final class Shared {

    private static ConfigurableApplicationContext context;

    private Shared() {
    }

    static synchronized ApplicationContext context() {
        if (context == null) {
            context = new AnnotationConfigApplicationContext(SharedConfiguration.class);
        }
        return context;
    }
}

@Configuration(proxyBeanMethods = false)
class SharedConfiguration {

    /** Runs in the refresh, outside of every creation. */
    @Bean
    static BeanFactoryPostProcessor processor() {
        return beanFactory -> Made.processed();
    }

    @Bean
    StringBuilder shared() {
        return new StringBuilder(Made.shared());
    }
}

class SharedFirstRecorded {

    @Test
    void test() {
        assertEquals("shared", Shared.context().getBean("shared").toString());
    }
}

class SharedSecondRecorded {

    @Test
    void test() {
        assertEquals("shared", Shared.context().getBean("shared").toString());
    }
}

/** Spring Boot calls the runner after the refresh. */
@SpringBootConfiguration(proxyBeanMethods = false)
class RunnerConfiguration {

    @Bean
    ApplicationRunner runner() {
        return arguments -> Made.ran();
    }

    static ConfigurableApplicationContext run() {
        SpringApplication application = new SpringApplication(RunnerConfiguration.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        return application.run();
    }
}

/** An application that tests start themselves and share. */
final class SharedApplication {

    private static ConfigurableApplicationContext context;

    private SharedApplication() {
    }

    static synchronized ApplicationContext context() {
        if (context == null) {
            context = RunnerConfiguration.run();
        }
        return context;
    }
}

class RunFirstRecorded {

    @Test
    void test() {
        assertTrue(SharedApplication.context().containsBean("runner"));
    }
}

class RunSecondRecorded {

    @Test
    void test() {
        assertTrue(SharedApplication.context().containsBean("runner"));
    }
}

class RunOwnRecorded {

    @Test
    void test() {
        try (ConfigurableApplicationContext context = RunnerConfiguration.run()) {
            assertTrue(context.containsBean("runner"));
        }
    }
}

@Configuration(proxyBeanMethods = false)
class BackgroundConfiguration {

    @Bean
    Executor bootstrapExecutor() {
        return new SimpleAsyncTaskExecutor("bootstrap-");
    }

    /** Spring starts this creation at boot on the executor and, because it is lazy, does not wait for it. */
    @Bean(bootstrap = Bean.Bootstrap.BACKGROUND)
    @Lazy
    StringBuilder background() {
        Gate.pass();
        return new StringBuilder(Made.background());
    }

    /** The main thread creates it and has the lock of the singletons meanwhile. The other thread must not need it. */
    @Bean
    Object waiting() {
        Gate.await(Gate.ENTERED);
        return new Object();
    }
}

@SpringJUnitConfig(BackgroundConfiguration.class)
class BackgroundFirstRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        Gate.OPEN.countDown();
        assertEquals("background", context.getBean("background").toString());
    }
}

@SpringJUnitConfig(BackgroundConfiguration.class)
class BackgroundSecondRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertEquals("background", context.getBean("background").toString());
    }
}

/** Registers a bean as generated code does: with a supplier of the instance. */
class SupplyingInitializer implements ApplicationContextInitializer<GenericApplicationContext> {

    @Override
    public void initialize(GenericApplicationContext context) {
        context.registerBean("supplied", StringBuilder.class, () -> new StringBuilder(Made.supplied()),
                definition -> definition.setLazyInit(true));
    }
}

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = Nothing.class, initializers = SupplyingInitializer.class)
class SuppliedFirstRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertEquals("supplied", context.getBean("supplied").toString());
    }
}

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = Nothing.class, initializers = SupplyingInitializer.class)
class SuppliedSecondRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertEquals("supplied", context.getBean("supplied").toString());
    }
}

class Plain {

    final String text = Made.plain();
}

class Holder {

    final Plain plain;

    Holder(Plain plain) {
        this.plain = plain;
        Made.held();
    }
}

class Left {

    @Autowired
    Right right;
}

class Right {

    @Autowired
    Left left;
}

class SmartFactory implements SmartFactoryBean<StringBuilder> {

    @Override
    public StringBuilder getObject() {
        return new StringBuilder(Made.smart());
    }

    @Override
    public Class<?> getObjectType() {
        return StringBuilder.class;
    }
}

class Session {

    String name() {
        return Made.session();
    }
}

/** What ordinary applications have next to their singletons. */
@Configuration(proxyBeanMethods = false)
class OrdinaryConfiguration {

    @Bean
    @Scope("prototype")
    Plain plain() {
        return new Plain();
    }

    @Bean
    @Lazy
    Holder holder(ObjectProvider<Plain> plain) {
        return new Holder(plain.getObject());
    }

    @Bean
    @Lazy
    Left left() {
        return new Left();
    }

    @Bean
    @Lazy
    Right right() {
        return new Right();
    }

    @Bean
    @Lazy
    SmartFactory smart() {
        return new SmartFactory();
    }

    @Bean
    @Lazy
    Object broken() {
        throw new IllegalArgumentException("on purpose");
    }

    @Bean
    @Scope(value = "prototype", proxyMode = ScopedProxyMode.TARGET_CLASS)
    Session session() {
        return new Session();
    }
}

@SpringJUnitConfig(OrdinaryConfiguration.class)
class OrdinaryRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() throws Exception {
        assertEquals("plain", context.getBean(Plain.class).text);
        assertEquals("plain", context.getBean(Holder.class).plain.text);
        Left left = context.getBean(Left.class);
        assertSame(left, left.right.left);
        assertEquals("smart", context.getBean("smart").toString());
        assertEquals("session", context.getBean(Session.class).name());
        assertThrows(BeanCreationException.class, () -> context.getBean("broken"));
        // What a test does on other threads is as much its own.
        assertEquals("after", CompletableFuture.supplyAsync(Made::after).get(30, TimeUnit.SECONDS));
    }
}

@Configuration(proxyBeanMethods = false)
class OwnCacheConfiguration {

    @Bean
    StringBuilder cached() {
        return new StringBuilder(Made.cached());
    }
}

@SpringJUnitConfig(OwnCacheConfiguration.class)
@BootstrapWith(OwnCache.Bootstrapper.class)
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class OwnCacheFirstRecorded {

    @Autowired
    StringBuilder cached;

    @Test
    void test() {
        assertEquals("cached", cached.toString());
    }
}

@SpringJUnitConfig(OwnCacheConfiguration.class)
@BootstrapWith(OwnCache.Bootstrapper.class)
@TestExecutionListeners(DependencyInjectionTestExecutionListener.class)
class OwnCacheSecondRecorded {

    @Autowired
    StringBuilder cached;

    @Test
    void test() {
        assertEquals("cached", cached.toString());
    }
}
