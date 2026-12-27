package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import com.github.benmanes.caffeine.cache.AsyncCacheLoader;
import com.github.benmanes.caffeine.cache.AsyncLoadingCache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.Banner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.cache.interceptor.KeyGenerator;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.core.MethodParameter;
import org.springframework.core.ResolvableType;
import org.springframework.core.codec.AbstractDecoder;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerCodecConfigurer;
import org.springframework.jdbc.support.SQLErrorCodes;
import org.springframework.jdbc.support.SQLErrorCodesFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.reactive.server.HttpHandlerConnector;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.ReactiveTransaction;
import org.springframework.transaction.ReactiveTransactionManager;
import org.springframework.transaction.reactive.TransactionCallback;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.util.MimeType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.reactive.BindingContext;
import org.springframework.web.reactive.config.EnableWebFlux;
import org.springframework.web.reactive.config.WebFluxConfigurer;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFilterFunction;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.server.HandlerFilterFunction;
import org.springframework.web.reactive.function.server.HandlerFunction;
import org.springframework.web.reactive.function.server.RequestPredicates;
import org.springframework.web.reactive.function.server.RouterFunctions;
import org.springframework.web.reactive.function.server.ServerRequest;
import org.springframework.web.reactive.function.server.ServerResponse;
import org.springframework.web.reactive.result.method.HandlerMethodArgumentResolver;
import org.springframework.web.reactive.result.method.annotation.ArgumentResolverConfigurer;
import org.springframework.web.reactive.result.method.annotation.ResponseEntityExceptionHandler;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebExceptionHandler;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.server.WebHandler;
import org.springframework.web.server.adapter.WebHttpHandlerBuilder;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/** Stands for the code that makes a value after the method that promised it has returned. */
final class Later {

    private Later() {
    }

    static String loaded() {
        return "loaded";
    }

    static String completed() {
        return "completed";
    }

    static String key() {
        return "key";
    }

    static String sent() {
        return "sent";
    }

    static String stamped() {
        return "stamped";
    }

    static String tagged() {
        return "tagged";
    }

    static String future() {
        return "future";
    }

    static String mono() {
        return "mono";
    }

    static String answered() {
        return "answered";
    }

    static String recovered() {
        return "recovered";
    }

    static String routed() {
        return "routed";
    }

    static String around() {
        return "around";
    }

    static String promised() {
        return "promised";
    }

    static String cached() {
        return "cached";
    }

    static String bootWarmed() {
        return "boot-warmed";
    }

    static String lazyWarmed() {
        return "lazy-warmed";
    }

    static String plainLoaded() {
        return "plain-loaded";
    }

    static boolean badgeSupported(Class<?> type) {
        return type == Badge.class;
    }

    static String badgeRead(String raw) {
        return "badge:" + raw;
    }

    static String errorHandled(String reason) {
        return "handled:" + reason;
    }

    static String decoded(String raw) {
        return "decoded:" + raw;
    }

    static String inReactiveTx() {
        return "tx-ok";
    }
}

/** A loader of a cache of Caffeine. The cache keeps the future, and with it the value that the future gets later. */
class OwnLoader implements AsyncCacheLoader<String, String> {

    /** Opens when the loader has returned, so that the value is made after that. */
    static final CountDownLatch RETURNED = new CountDownLatch(1);

    @Override
    public CompletableFuture<String> asyncLoad(String key, Executor executor) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                RETURNED.await(1, TimeUnit.MINUTES);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Later.loaded();
        }, executor);
    }
}

/** The same with a future that somebody else completes. */
class PendingLoader implements AsyncCacheLoader<String, String>, Runnable {

    private final CompletableFuture<String> response = new CompletableFuture<>();

    @Override
    public CompletableFuture<String> asyncLoad(String key, Executor executor) {
        return response;
    }

    @Override
    public void run() {
        response.complete(Later.completed());
    }
}

class Prices {

    final PendingLoader pending = new PendingLoader();
    final AsyncLoadingCache<String, String> delayed = Caffeine.newBuilder().buildAsync(new OwnLoader());
    final AsyncLoadingCache<String, String> promised = Caffeine.newBuilder().buildAsync(pending);
}

@Configuration
class LoaderConfiguration {

    @Bean
    Prices prices() {
        return new Prices();
    }
}

@SpringJUnitConfig(LoaderConfiguration.class)
class LoaderFirstRecorded {

    @Autowired
    Prices prices;

    @Test
    void test() throws Exception {
        CompletableFuture<String> delayed = prices.delayed.get("tea");
        OwnLoader.RETURNED.countDown();
        assertEquals("loaded", delayed.get(1, TimeUnit.MINUTES));
        CompletableFuture<String> promised = prices.promised.get("tea");
        prices.pending.run();
        assertEquals("completed", promised.get(1, TimeUnit.MINUTES));
    }
}

@SpringJUnitConfig(LoaderConfiguration.class)
class LoaderSecondRecorded {

    @Autowired
    Prices prices;

    @Test
    void test() throws Exception {
        assertEquals("loaded", prices.delayed.get("tea").get(1, TimeUnit.MINUTES));
        assertEquals("completed", prices.promised.get("tea").get(1, TimeUnit.MINUTES));
    }
}

/** A contract of a library that the recorder does not know, with a result whose value is made when somebody asks. */
class LazyKeys implements KeyGenerator {

    @Override
    public Object generate(Object target, Method method, Object... parameters) {
        return Mono.fromSupplier(Later::key);
    }
}

@SpringJUnitConfig(LoaderConfiguration.class)
class LazyKeptRecorded {

    @Test
    void test() {
        assertEquals("key", ((Mono<?>) new LazyKeys().generate(this, null)).block());
    }
}

/** No context and nothing else that is kept. */
class LazyAloneRecorded {

    @Test
    void test() {
        assertEquals("key", ((Mono<?>) new LazyKeys().generate(this, null)).block());
    }
}

/** An ordinary method that runs on another thread. Nothing keeps its future. */
class Mailer {

    @Async
    public CompletableFuture<String> send(String name) {
        return CompletableFuture.completedFuture(Later.sent() + " to " + name);
    }
}

@Configuration
@EnableAsync
class MailerConfiguration {

    @Bean
    Mailer mailer() {
        return new Mailer();
    }
}

@SpringJUnitConfig(MailerConfiguration.class)
class MailerFirstRecorded {

    @Autowired
    Mailer mailer;

    @Test
    void test() throws Exception {
        assertEquals("sent to first", mailer.send("first").get(1, TimeUnit.MINUTES));
    }
}

@SpringJUnitConfig(MailerConfiguration.class)
class MailerSecondRecorded {

    @Autowired
    Mailer mailer;

    @Test
    void test() throws Exception {
        assertEquals("sent to second", mailer.send("second").get(1, TimeUnit.MINUTES));
    }
}

/** Ordinary controllers of Spring MVC with results that are made later. */
@RestController
class LaterController {

    @GetMapping("/future")
    CompletableFuture<String> future() {
        return CompletableFuture.supplyAsync(Later::future);
    }

    @GetMapping("/mono")
    Mono<String> mono() {
        return Mono.fromSupplier(Later::mono);
    }
}

@Configuration
@EnableWebMvc
class LaterConfiguration {

    @Bean
    LaterController laterController() {
        return new LaterController();
    }

    static String fetch(WebApplicationContext context, String path) throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
        MvcResult started = mvc.perform(get(path)).andReturn();
        return mvc.perform(asyncDispatch(started)).andReturn().getResponse().getContentAsString();
    }
}

@SpringJUnitWebConfig(LaterConfiguration.class)
class LaterFirstRecorded {

    @Autowired
    WebApplicationContext context;

    @Test
    void test() throws Exception {
        assertEquals("future", LaterConfiguration.fetch(context, "/future"));
        assertEquals("mono", LaterConfiguration.fetch(context, "/mono"));
    }
}

@SpringJUnitWebConfig(LaterConfiguration.class)
class LaterSecondRecorded {

    @Autowired
    WebApplicationContext context;

    @Test
    void test() throws Exception {
        assertEquals("future", LaterConfiguration.fetch(context, "/future"));
        assertEquals("mono", LaterConfiguration.fetch(context, "/mono"));
    }
}

/** A filter of a WebClient, written as a class. Spring asks it for every exchange. */
class Stamp implements ExchangeFilterFunction {

    @Override
    public Mono<ClientResponse> filter(ClientRequest request, ExchangeFunction next) {
        return next.exchange(ClientRequest.from(request).header("X-Stamp", Later.stamped()).build());
    }
}

/** A filter of a reactive server, written as a class. Spring asks it for every exchange. */
class Tag implements WebFilter {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        exchange.getResponse().getHeaders().add("X-Tag", Later.tagged());
        return chain.filter(exchange);
    }
}

/** The handler of a reactive server, written as a class. */
class Answer implements WebHandler {

    @Override
    public Mono<Void> handle(ServerWebExchange exchange) {
        if (exchange.getRequest().getPath().value().equals("/broken")) {
            return Mono.error(new IllegalStateException("broken"));
        }
        exchange.getResponse().getHeaders().add("X-Answer", Later.answered());
        return exchange.getResponse().setComplete();
    }
}

class Recovery implements WebExceptionHandler {

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable failure) {
        exchange.getResponse().getHeaders().add("X-Recovery", Later.recovered());
        return exchange.getResponse().setComplete();
    }
}

/** A functional endpoint and a filter around it, written as classes. */
class Routed implements HandlerFunction<ServerResponse> {

    @Override
    public Mono<ServerResponse> handle(ServerRequest request) {
        return ServerResponse.ok().header("X-Routed", Later.routed()).build();
    }
}

class Around implements HandlerFilterFunction<ServerResponse, ServerResponse> {

    @Override
    public Mono<ServerResponse> filter(ServerRequest request, HandlerFunction<ServerResponse> next) {
        return next.handle(request).flatMap(response -> ServerResponse.from(response)
                .header("X-Around", Later.around()).build());
    }
}

@Configuration
class ReactiveConfiguration {

    /** Answers with the stamp of the request, without a network. */
    @Bean
    WebClient client() {
        return WebClient.builder().filter(new Stamp())
                .exchangeFunction(request -> Mono.just(ClientResponse.create(HttpStatus.OK)
                        .header("Content-Type", "text/plain")
                        .body(String.valueOf(request.headers().getFirst("X-Stamp"))).build()))
                .build();
    }

    @Bean
    WebTestClient server() {
        return WebTestClient.bindToServer(new HttpHandlerConnector(WebHttpHandlerBuilder.webHandler(new Answer())
                .filter(new Tag()).exceptionHandler(new Recovery()).build())).build();
    }

    @Bean
    WebTestClient routes() {
        return WebTestClient.bindToRouterFunction(RouterFunctions.route(RequestPredicates.GET("/routed"), new Routed())
                .filter(new Around())).build();
    }

    static void exchange(WebClient client, WebTestClient server, WebTestClient routes) {
        assertEquals("stamped", client.get().uri("http://localhost/stamp").retrieve().bodyToMono(String.class).block());
        server.get().uri("/tag").exchange().expectHeader().valueEquals("X-Tag", "tagged")
                .expectHeader().valueEquals("X-Answer", "answered");
        server.get().uri("/broken").exchange().expectHeader().valueEquals("X-Recovery", "recovered");
        routes.get().uri("/routed").exchange().expectHeader().valueEquals("X-Routed", "routed")
                .expectHeader().valueEquals("X-Around", "around");
    }
}

@SpringJUnitConfig(ReactiveConfiguration.class)
class ReactiveFirstRecorded {

    @Autowired
    WebClient client;
    @Autowired
    @Qualifier("server")
    WebTestClient server;
    @Autowired
    @Qualifier("routes")
    WebTestClient routes;

    @Test
    void test() {
        ReactiveConfiguration.exchange(client, server, routes);
    }
}

@SpringJUnitConfig(ReactiveConfiguration.class)
class ReactiveSecondRecorded {

    @Autowired
    WebClient client;
    @Autowired
    @Qualifier("server")
    WebTestClient server;
    @Autowired
    @Qualifier("routes")
    WebTestClient routes;

    @Test
    void test() {
        ReactiveConfiguration.exchange(client, server, routes);
    }
}

/** A bean that is a future. The context keeps it, and with it the value that it gets after the context has started. */
@Configuration
class PromisedConfiguration {

    /** Opens when a test has the bean, so that the value is made after the context has booted. */
    static final CountDownLatch STARTED = new CountDownLatch(1);

    @Bean
    CompletableFuture<String> promised() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                STARTED.await(1, TimeUnit.MINUTES);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Later.promised();
        });
    }
}

@SpringJUnitConfig(PromisedConfiguration.class)
class PromisedFirstRecorded {

    @Autowired
    CompletableFuture<String> promised;

    @Test
    void test() throws Exception {
        PromisedConfiguration.STARTED.countDown();
        assertEquals("promised", promised.get(1, TimeUnit.MINUTES));
    }
}

@SpringJUnitConfig(PromisedConfiguration.class)
class PromisedSecondRecorded {

    @Autowired
    CompletableFuture<String> promised;

    @Test
    void test() throws Exception {
        assertEquals("promised", promised.get(1, TimeUnit.MINUTES));
    }
}

/** A bean that is a publisher which remembers its value. Nothing tells when the value is made. */
@Configuration
class RememberedConfiguration {

    @Bean
    Mono<String> remembered() {
        return Mono.fromSupplier(Later::cached).cache();
    }
}

@SpringJUnitConfig(RememberedConfiguration.class)
class RememberedRecorded {

    @Autowired
    Mono<String> remembered;

    @Test
    void test() {
        assertEquals("cached", remembered.block());
    }
}

/** A bean factory that a test never destroys, in a static field: any later test class may read it. */
class LeftFactoryRecorded {

    static DefaultListableBeanFactory factory;

    @Test
    void test() {
        factory = new DefaultListableBeanFactory();
        factory.registerSingleton("value", "ok");
        assertEquals(true, factory.isSingleton("value"));
    }
}

/** A bean that others configure after its creation. */
class Setting {

    String value = "";
}

final class Settled {

    private Settled() {
    }

    static String refreshed() {
        return "refreshed";
    }

    static String ran() {
        return "ran";
    }
}

class SettingListener implements ApplicationListener<ContextRefreshedEvent> {

    private final Setting setting;

    SettingListener(Setting setting) {
        this.setting = setting;
    }

    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        setting.value += Settled.refreshed();
    }
}

@Configuration(proxyBeanMethods = false)
class SettingConfiguration {

    @Bean
    Setting setting() {
        return new Setting();
    }

    @Bean
    SettingListener settingListener(Setting setting) {
        return new SettingListener(setting);
    }

    @Bean
    ApplicationRunner settingRunner(Setting setting) {
        return arguments -> setting.value += Settled.ran();
    }
}

/** Leaves a context that nothing reaches, and a bean of it in a static field. */
class LeftSettingRecorded {

    static Setting setting;

    @Test
    void test() {
        setting = new AnnotationConfigApplicationContext(SettingConfiguration.class).getBean(Setting.class);
        assertEquals("refreshed", setting.value);
    }
}

class LeftApplicationSettingRecorded {

    static Setting setting;

    @Test
    void test() {
        SpringApplication application = new SpringApplication(SettingConfiguration.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setBannerMode(Banner.Mode.OFF);
        application.setLogStartupInfo(false);
        // The hook would reach the context.
        application.setRegisterShutdownHook(false);
        setting = application.run().getBean(Setting.class);
        assertEquals("refreshedran", setting.value);
    }
}

class DroppedSettingRecorded {

    @Test
    void test() {
        assertEquals("refreshed", new AnnotationConfigApplicationContext(SettingConfiguration.class)
                .getBean(Setting.class).value);
    }
}

/** Makes Spring read its own table with a bean factory. */
class ErrorCodesRecorded {

    @Test
    void test() {
        assertNotNull(SQLErrorCodesFactory.getInstance().getErrorCodes("H2").getDuplicateKeyCodes());
    }
}

/** Code of the project that runs for each message of the log. */
class CountedLog extends Handler {

    static int asked;

    @Override
    public void publish(LogRecord record) {
        asked++;
    }

    @Override
    public void flush() {
    }

    @Override
    public void close() {
    }
}

/** The same table while code of the project runs in the windows of the bean factory: that logs what it creates. */
class ErrorCodesWithOwnCodeRecorded {

    @Test
    void test() {
        Logger logger = Logger.getLogger("org.springframework.beans");
        CountedLog handler = new CountedLog();
        logger.addHandler(handler);
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        try {
            assertNotNull(SQLErrorCodesFactory.getInstance().getErrorCodes("H2").getDuplicateKeyCodes());
        } finally {
            logger.setLevel(Level.INFO);
            logger.removeHandler(handler);
        }
        assertTrue(CountedLog.asked > 0);
    }
}

/** Spring finds a table of the project too, whose codes a method of the project makes. */
class ErrorCodesOfTheProjectRecorded {

    static SQLErrorCodes create() {
        SQLErrorCodes made = new SQLErrorCodes();
        made.setDuplicateKeyCodes(LeftBean.code());
        return made;
    }

    @Test
    void test() {
        assertEquals("1", SQLErrorCodesFactory.getInstance().getErrorCodes("Own").getDuplicateKeyCodes()[0]);
    }
}

/** The table of the project names this class. */
class OwnTranslator implements org.springframework.jdbc.support.SQLExceptionTranslator {

    @Override
    public org.springframework.dao.DataAccessException translate(String task, String sql, java.sql.SQLException e) {
        return new org.springframework.dao.DataRetrievalFailureException(task);
    }

    static void use() {
        assertNotNull(SQLErrorCodesFactory.getInstance().getErrorCodes("Own").getCustomSqlExceptionTranslator()
                .translate("task", "sql", new java.sql.SQLException()));
    }
}

class OwnTranslatorRecorded {

    @Test
    void test() {
        OwnTranslator.use();
    }
}

class OwnTranslatorAgainRecorded {

    @Test
    void test() {
        OwnTranslator.use();
    }
}

/** Leaves the same kind of object, but from a bean factory of its own with a method of the project. */
class OwnErrorCodesRecorded {

    static Object codes;

    @Test
    void test() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerBeanDefinition("codes", new RootBeanDefinition(SQLErrorCodes.class, () -> {
            SQLErrorCodes made = new SQLErrorCodes();
            made.setDuplicateKeyCodes(LeftBean.code());
            return made;
        }));
        codes = factory.getBean("codes");
        assertNotNull(codes);
    }
}

class LeftBean {

    static String code() {
        return "1";
    }
}

/** Leaves a bean in a static field, and not the bean factory that made it. */
class LeftBeanRecorded {

    static Object bean;

    @Test
    void test() {
        DefaultListableBeanFactory factory = new DefaultListableBeanFactory();
        factory.registerBeanDefinition("used", new RootBeanDefinition(LeftBean.class));
        bean = factory.getBean("used");
        assertNotNull(bean);
    }
}

/** Leaves two bean factories that nothing outside of the class reaches. The first one makes a bean of the project. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class OwnFactoryRecorded {

    private final DefaultListableBeanFactory factory = new DefaultListableBeanFactory();

    @Test
    void test() {
        factory.registerBeanDefinition("used", new RootBeanDefinition(LeftBean.class));
        assertNotNull(factory.getBean("used"));
        DefaultListableBeanFactory local = new DefaultListableBeanFactory();
        local.registerSingleton("value", "ok");
        assertEquals(true, local.isSingleton("value"));
    }
}

class PlainKeys implements KeyGenerator {

    @Override
    public Object generate(Object target, Method method, Object... parameters) {
        return Later.key();
    }
}

/** Comes after it and has nothing to do with it. */
class AfterFactoryRecorded {

    @Test
    void test() {
        assertEquals("key", new PlainKeys().generate(this, null));
    }
}

/**
 * Boot-time non-blocking warmup of an asynchronous cache: the loader starts during context boot and completes later
 * while a plain unit test without a context is running.
 */
class BootWarmLoader implements AsyncCacheLoader<String, String> {

    static final CountDownLatch RELEASE = new CountDownLatch(1);
    static final CountDownLatch COMPLETED = new CountDownLatch(1);

    @Override
    public CompletableFuture<String> asyncLoad(String key, Executor executor) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                RELEASE.await(1, TimeUnit.MINUTES);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String value = Later.bootWarmed();
            COMPLETED.countDown();
            return value;
        }, executor);
    }
}

class BootWarmCache {

    final AsyncLoadingCache<String, String> cache;

    BootWarmCache(AsyncCacheLoader<String, String> loader) {
        this.cache = Caffeine.newBuilder().buildAsync(loader);
    }
}

@Configuration
class BootWarmConfiguration {

    @Bean
    BootWarmLoader bootWarmLoader() {
        return new BootWarmLoader();
    }

    @Bean
    BootWarmCache bootWarmCache(AsyncCacheLoader<String, String> loader) {
        BootWarmCache cache = new BootWarmCache(loader);
        cache.cache.get("tea");
        return cache;
    }
}

@SpringJUnitConfig(BootWarmConfiguration.class)
class BootWarmFirstRecorded {

    @Autowired
    BootWarmCache cache;

    @Test
    void test() {
        assertEquals(true, cache != null);
    }
}

class BootWarmPlainRecorded {

    @Test
    void test() throws Exception {
        BootWarmLoader.RELEASE.countDown();
        assertEquals(true, BootWarmLoader.COMPLETED.await(1, TimeUnit.MINUTES));
    }
}

@SpringJUnitConfig(BootWarmConfiguration.class)
class BootWarmSecondRecorded {

    @Autowired
    BootWarmCache cache;

    @Test
    void test() throws Exception {
        assertEquals("boot-warmed", cache.cache.get("tea").get(1, TimeUnit.MINUTES));
    }
}

/**
 * Non-blocking load started by a context user and completed while a plain unit test without a context is running.
 */
class LazyWarmLoader implements AsyncCacheLoader<String, String> {

    static final CountDownLatch RELEASE = new CountDownLatch(1);
    static final CountDownLatch COMPLETED = new CountDownLatch(1);

    @Override
    public CompletableFuture<String> asyncLoad(String key, Executor executor) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                RELEASE.await(1, TimeUnit.MINUTES);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            String value = Later.lazyWarmed();
            COMPLETED.countDown();
            return value;
        }, executor);
    }
}

class LazyWarmCache {

    final AsyncLoadingCache<String, String> cache;

    LazyWarmCache(AsyncCacheLoader<String, String> loader) {
        this.cache = Caffeine.newBuilder().buildAsync(loader);
    }
}

@Configuration
class LazyWarmConfiguration {

    @Bean
    LazyWarmLoader lazyWarmLoader() {
        return new LazyWarmLoader();
    }

    @Bean
    LazyWarmCache lazyWarmCache(AsyncCacheLoader<String, String> loader) {
        return new LazyWarmCache(loader);
    }
}

@SpringJUnitConfig(LazyWarmConfiguration.class)
class LazyWarmFirstRecorded {

    @Autowired
    LazyWarmCache cache;

    @Test
    void test() {
        cache.cache.get("tea");
    }
}

class LazyWarmPlainRecorded {

    @Test
    void test() throws Exception {
        LazyWarmLoader.RELEASE.countDown();
        assertEquals(true, LazyWarmLoader.COMPLETED.await(1, TimeUnit.MINUTES));
    }
}

@SpringJUnitConfig(LazyWarmConfiguration.class)
class LazyWarmSecondRecorded {

    @Autowired
    LazyWarmCache cache;

    @Test
    void test() throws Exception {
        assertEquals("lazy-warmed", cache.cache.get("tea").get(1, TimeUnit.MINUTES));
    }
}

/** Precision control: a future that completes inside its own plain test class without any shared context stays scoped. */
class PlainFutureLoader implements AsyncCacheLoader<String, String> {

    static final CountDownLatch RETURNED = new CountDownLatch(1);

    @Override
    public CompletableFuture<String> asyncLoad(String key, Executor executor) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                RETURNED.await(1, TimeUnit.MINUTES);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return Later.plainLoaded();
        }, executor);
    }
}

class PlainFutureRecorded {

    @Test
    void test() throws Exception {
        AsyncLoadingCache<String, String> cache = Caffeine.newBuilder().buildAsync(new PlainFutureLoader());
        CompletableFuture<String> future = cache.get("tea");
        PlainFutureLoader.RETURNED.countDown();
        assertEquals("plain-loaded", future.get(1, TimeUnit.MINUTES));
    }
}

/** Ordinary WebFlux contracts asked per exchange: argument resolver, exception handler advice, decoder, reactive tx. */
record Badge(String label) {
}

class BadgeResolver implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return Later.badgeSupported(parameter.getParameterType());
    }

    @Override
    public Mono<Object> resolveArgument(MethodParameter parameter, BindingContext bindingContext,
            ServerWebExchange exchange) {
        String header = exchange.getRequest().getHeaders().getFirst("X-Badge");
        return Mono.just(new Badge(Later.badgeRead(header == null ? "none" : header)));
    }
}

record Ticket(String body) {
}

class TicketDecoder extends AbstractDecoder<Ticket> {

    TicketDecoder() {
        super(new MimeType("application", "x-ticket"));
    }

    @Override
    public boolean canDecode(ResolvableType elementType, MimeType mimeType) {
        return Ticket.class.isAssignableFrom(elementType.toClass()) && super.canDecode(elementType, mimeType);
    }

    @Override
    public Flux<Ticket> decode(Publisher<DataBuffer> inputStream, ResolvableType elementType, MimeType mimeType,
            Map<String, Object> hints) {
        return Flux.from(inputStream).map(buffer -> {
            byte[] bytes = new byte[buffer.readableByteCount()];
            buffer.read(bytes);
            org.springframework.core.io.buffer.DataBufferUtils.release(buffer);
            return new Ticket(Later.decoded(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)));
        });
    }

    @Override
    public Mono<Ticket> decodeToMono(Publisher<DataBuffer> inputStream, ResolvableType elementType, MimeType mimeType,
            Map<String, Object> hints) {
        return decode(inputStream, elementType, mimeType, hints).next();
    }
}

@RestControllerAdvice
class GlobalReactiveErrors extends ResponseEntityExceptionHandler {

    @Override
    protected Mono<ResponseEntity<Object>> handleExceptionInternal(Exception ex, Object body, HttpHeaders headers,
            HttpStatusCode status, ServerWebExchange exchange) {
        return Mono.just(ResponseEntity.status(status).body(Later.errorHandled(ex.getMessage())));
    }
}

@RestController
class WebFluxDemoController {

    @GetMapping("/badge")
    Mono<String> badge(Badge badge) {
        return Mono.just(badge.label());
    }

    @PostMapping(path = "/ticket", consumes = "application/x-ticket")
    Mono<String> ticket(@RequestBody Ticket ticket) {
        return Mono.just(ticket.body());
    }

    @GetMapping("/fail")
    Mono<String> fail() {
        return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST, "bad"));
    }
}

class ReactiveTxWork implements TransactionCallback<String> {

    @Override
    public Publisher<String> doInTransaction(ReactiveTransaction status) {
        return Mono.just(Later.inReactiveTx());
    }
}

@Configuration
@EnableWebFlux
class WebFluxContractsConfiguration implements WebFluxConfigurer {

    @Override
    public void configureArgumentResolvers(ArgumentResolverConfigurer configurer) {
        configurer.addCustomResolver(new BadgeResolver());
    }

    @Override
    public void configureHttpMessageCodecs(ServerCodecConfigurer configurer) {
        configurer.customCodecs().register(new TicketDecoder());
    }

    @Bean
    WebFluxDemoController webFluxDemoController() {
        return new WebFluxDemoController();
    }

    @Bean
    GlobalReactiveErrors globalReactiveErrors() {
        return new GlobalReactiveErrors();
    }

    static void exercise(ApplicationContext context) {
        WebTestClient client = WebTestClient.bindToApplicationContext(context).build();
        client.get().uri("/badge").header("X-Badge", "vip").exchange()
                .expectStatus().isOk().expectBody(String.class).isEqualTo("badge:vip");
        client.post().uri("/ticket").contentType(MediaType.parseMediaType("application/x-ticket"))
                .bodyValue("row7").exchange()
                .expectStatus().isOk().expectBody(String.class).isEqualTo("decoded:row7");
        client.get().uri("/fail").exchange().expectStatus().isBadRequest();
        ReactiveTransaction tx = (ReactiveTransaction) Proxy.newProxyInstance(
                ReactiveTransaction.class.getClassLoader(), new Class<?>[] {ReactiveTransaction.class},
                (proxy, method, args) -> method.getReturnType() == boolean.class ? false : null);
        ReactiveTransactionManager manager = (ReactiveTransactionManager) Proxy.newProxyInstance(
                ReactiveTransactionManager.class.getClassLoader(), new Class<?>[] {ReactiveTransactionManager.class},
                (proxy, method, args) -> method.getName().equals("getReactiveTransaction")
                        ? Mono.just(tx) : Mono.empty());
        assertEquals("tx-ok", TransactionalOperator.create(manager).execute(new ReactiveTxWork()).blockFirst());
    }
}

@SpringJUnitConfig(WebFluxContractsConfiguration.class)
class WebFluxContractsFirstRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        WebFluxContractsConfiguration.exercise(context);
    }
}

@SpringJUnitConfig(WebFluxContractsConfiguration.class)
class WebFluxContractsSecondRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        WebFluxContractsConfiguration.exercise(context);
    }
}
