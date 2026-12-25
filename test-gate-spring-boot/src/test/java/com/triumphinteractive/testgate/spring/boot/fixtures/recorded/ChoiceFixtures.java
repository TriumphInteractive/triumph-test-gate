package com.triumphinteractive.testgate.spring.boot.fixtures.recorded;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import jakarta.validation.Validator;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.hibernate.validator.messageinterpolation.ParameterMessageInterpolator;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.annotation.JsonDeserialize;
import tools.jackson.databind.annotation.JsonSerialize;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.aop.framework.ProxyFactory;
import org.springframework.aop.support.DefaultPointcutAdvisor;
import org.springframework.aop.support.StaticMethodMatcherPointcut;
import org.springframework.beans.factory.FactoryBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.beans.factory.config.CustomScopeConfigurer;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.CachePut;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.cache.interceptor.KeyGenerator;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.context.event.SmartApplicationListener;
import org.springframework.context.support.SimpleThreadScope;
import org.springframework.core.MethodParameter;
import org.springframework.core.convert.TypeDescriptor;
import org.springframework.core.convert.converter.ConditionalGenericConverter;
import org.springframework.core.convert.converter.Converter;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockFilterConfig;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletConfig;
import org.springframework.stereotype.Controller;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.HandlerMethodReturnValueHandler;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Stands for the code behind something that a framework keeps: an answer or a result. Each method is entered once, by
 * the test class that comes first.
 */
class Chosen {

    static boolean resolver() {
        return false;
    }

    static String price() {
        return "price";
    }

    static String refilled() {
        return "refilled";
    }

    static String discount() {
        return "discount";
    }

    static boolean converter() {
        return false;
    }

    static boolean listener() {
        return false;
    }

    static String servlet() {
        return "servlet";
    }

    static String filter() {
        return "filter";
    }

    static int serializer() {
        return 1;
    }

    static int deserializer() {
        return 1;
    }

    static String key() {
        return "key";
    }

    static String asked() {
        return "asked";
    }

    static int limit() {
        return 0;
    }

    static String tool() {
        return "tool";
    }

    static boolean advised() {
        return true;
    }
}

/** Stands for the code that a framework runs each time. Every test class that uses it enters it. */
class Used {

    static String resolved() {
        return "resolved";
    }

    static boolean intercepted() {
        return true;
    }

    static String basket() {
        return "basket";
    }

    static String plain() {
        return "plain";
    }

    static String cleared() {
        return "cleared";
    }

    static String each() {
        return "each";
    }

    static String converted() {
        return "converted";
    }

    static String heard() {
        return "heard";
    }

    static String filtered() {
        return "filtered";
    }

    static int written() {
        return 1;
    }

    static int read() {
        return 1;
    }

    static int compared() {
        return 0;
    }

    static String alone() {
        return "alone";
    }

    static String after() {
        return "after";
    }

    static String piece() {
        return "piece";
    }

    static boolean valid() {
        return true;
    }

    static String work() {
        return "work";
    }

    static String around() {
        return "around ";
    }

    static String greeted() {
        return "greeted";
    }
}

record Visitor(String name) {
}

record Guest(String name) {
}

record Reply(String text) {
}

/** Spring MVC asks once for each parameter whether the resolver supports it, and remembers the answer. */
class OwnResolver implements HandlerMethodArgumentResolver {

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.getParameterType() == Guest.class
                || (parameter.getParameterType() == Visitor.class && Chosen.resolver());
    }

    @Override
    public Object resolveArgument(MethodParameter parameter, ModelAndViewContainer container, NativeWebRequest request,
            WebDataBinderFactory factory) {
        return new Guest(Used.resolved());
    }
}

/** Spring MVC asks for every call whether the handler supports the return type. */
class OwnHandler implements HandlerMethodReturnValueHandler {

    @Override
    public boolean supportsReturnType(MethodParameter returnType) {
        return returnType.getParameterType() == Reply.class;
    }

    @Override
    public void handleReturnValue(Object value, MethodParameter returnType, ModelAndViewContainer container,
            NativeWebRequest request) throws IOException {
        container.setRequestHandled(true);
        request.getNativeResponse(HttpServletResponse.class).getWriter().write(((Reply) value).text());
    }
}

class OwnInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        return Used.intercepted();
    }
}

@Controller
class Greeting {

    @Autowired
    ApplicationContext context;

    @GetMapping("/hello")
    @ResponseBody
    String hello(Visitor visitor) {
        return visitor.name();
    }

    @GetMapping("/guest")
    @ResponseBody
    String guest(Guest guest) {
        return guest.name();
    }

    @GetMapping("/reply")
    Reply reply() {
        return new Reply("reply");
    }

    @GetMapping("/basket")
    @ResponseBody
    String basket() {
        return context.getBean("basket").toString();
    }
}

@Configuration
@EnableWebMvc
class ResolverConfiguration implements WebMvcConfigurer {

    @Override
    public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
        resolvers.add(new OwnResolver());
    }

    @Override
    public void addReturnValueHandlers(List<HandlerMethodReturnValueHandler> handlers) {
        handlers.add(new OwnHandler());
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new OwnInterceptor());
    }

    @Bean
    Greeting greeting() {
        return new Greeting();
    }

    @Bean
    @Scope(WebApplicationContext.SCOPE_REQUEST)
    StringBuilder basket() {
        return new StringBuilder(Used.basket());
    }
}

final class Web {

    private Web() {
    }

    static String get(WebApplicationContext context, String address) throws Exception {
        return MockMvcBuilders.webAppContextSetup(context).build().perform(MockMvcRequestBuilders.get(address))
                .andReturn().getResponse().getContentAsString();
    }
}

@SpringJUnitWebConfig(ResolverConfiguration.class)
class ResolverFirstRecorded {

    @Autowired
    WebApplicationContext context;

    @Test
    void test() throws Exception {
        assertEquals("first", Web.get(context, "/hello?name=first"));
        assertEquals("resolved", Web.get(context, "/guest"));
    }
}

/** Never enters the resolver: Spring MVC knows already that it does not support the parameter. */
@SpringJUnitWebConfig(ResolverConfiguration.class)
class ResolverSecondRecorded {

    @Autowired
    WebApplicationContext context;

    @Test
    void test() throws Exception {
        assertEquals("second", Web.get(context, "/hello?name=second"));
        assertEquals("reply", Web.get(context, "/reply"));
        assertEquals("basket", Web.get(context, "/basket"));
    }
}

@SpringJUnitWebConfig(ResolverConfiguration.class)
class ResolverThirdRecorded {

    @Autowired
    WebApplicationContext context;

    @Test
    void test() throws Exception {
        assertEquals("resolved", Web.get(context, "/guest"));
        assertEquals("reply", Web.get(context, "/reply"));
    }
}

/** Behind an interface of the JDK, so that nothing in the graph leads from a caller to it. */
class Price implements Supplier<String> {

    @Override
    @Cacheable("prices")
    public String get() {
        return Chosen.price();
    }
}

interface Shelf {

    String plain();

    void clear();

    String refill();
}

class OwnShelf implements Shelf {

    @Override
    public String plain() {
        return Used.plain();
    }

    @Override
    @CacheEvict(value = "labels", allEntries = true)
    public void clear() {
        Used.cleared();
    }

    @Override
    @CachePut("labels")
    public String refill() {
        return Chosen.refilled();
    }
}

@Configuration
@EnableCaching
class CacheConfiguration {

    @Bean
    CacheManager cacheManager() {
        return new ConcurrentMapCacheManager("prices", "labels");
    }

    @Bean
    Price price() {
        return new Price();
    }

    @Bean
    OwnShelf shelf() {
        return new OwnShelf();
    }
}

@SpringJUnitConfig(CacheConfiguration.class)
class CacheFirstRecorded {

    @Autowired
    Supplier<String> price;

    @Autowired
    Shelf shelf;

    @Test
    void test() {
        assertEquals("price", price.get());
        assertEquals("refilled", shelf.refill());
    }
}

@SpringJUnitConfig(CacheConfiguration.class)
class CacheSecondRecorded {

    @Autowired
    Supplier<String> price;

    @Autowired
    Shelf shelf;

    @Test
    void test() {
        assertEquals("price", price.get());
        assertEquals("plain", shelf.plain());
        shelf.clear();
    }
}

@Configuration
class ScopeConfiguration {

    @Bean
    static CustomScopeConfigurer scopes() {
        CustomScopeConfigurer scopes = new CustomScopeConfigurer();
        scopes.addScope("thread", new SimpleThreadScope());
        return scopes;
    }

    @Bean
    @Scope("thread")
    StringBuilder discount() {
        return new StringBuilder(Chosen.discount());
    }

    @Bean
    @Scope("prototype")
    StringBuilder each() {
        return new StringBuilder(Used.each());
    }
}

@SpringJUnitConfig(ScopeConfiguration.class)
class ScopeFirstRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertEquals("discount", context.getBean("discount").toString());
        assertEquals("each", context.getBean("each").toString());
    }
}

@SpringJUnitConfig(ScopeConfiguration.class)
class ScopeSecondRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertSame(context.getBean("discount"), context.getBean("discount"));
        assertEquals("each", context.getBean("each").toString());
    }
}

/** A conversion service asks once for each pair of types whether the converter matches, and remembers the answer. */
class OwnConverter implements ConditionalGenericConverter {

    @Override
    public Set<ConvertiblePair> getConvertibleTypes() {
        return Set.of(new ConvertiblePair(String.class, StringBuilder.class));
    }

    @Override
    public boolean matches(TypeDescriptor source, TypeDescriptor target) {
        return Chosen.converter();
    }

    @Override
    public Object convert(Object source, TypeDescriptor sourceType, TypeDescriptor targetType) {
        return new StringBuilder("own");
    }
}

class PlainConverter implements Converter<String, StringBuffer> {

    @Override
    public StringBuffer convert(String source) {
        return new StringBuffer(Used.converted());
    }
}

/** Kept by a static field, as the shared conversion services of Spring are. No context is involved. */
final class Conversion {

    static final DefaultConversionService SERVICE = new DefaultConversionService();

    static {
        SERVICE.addConverter(new OwnConverter());
        SERVICE.addConverter(new PlainConverter());
    }

    private Conversion() {
    }
}

class ConverterFirstRecorded {

    @Test
    void test() {
        assertEquals("a", Conversion.SERVICE.convert("a", StringBuilder.class).toString());
        assertEquals("converted", Conversion.SERVICE.convert("b", StringBuffer.class).toString());
    }
}

class ConverterSecondRecorded {

    @Test
    void test() {
        assertEquals("a", Conversion.SERVICE.convert("a", StringBuilder.class).toString());
        assertEquals("converted", Conversion.SERVICE.convert("b", StringBuffer.class).toString());
    }
}

class Told extends ApplicationEvent {

    private static final long serialVersionUID = 1;

    Told(Object source) {
        super(source);
    }
}

/** A context asks once for each type of event and of source whether the listener supports it, and remembers the answer. */
class OwnListener implements SmartApplicationListener {

    @Override
    public boolean supportsEventType(Class<? extends ApplicationEvent> type) {
        return type == Told.class && Chosen.listener();
    }

    @Override
    public void onApplicationEvent(ApplicationEvent event) {
        throw new IllegalStateException("Supports no event");
    }
}

class PlainListener implements ApplicationListener<Told> {

    @Override
    public void onApplicationEvent(Told event) {
        Used.heard();
    }
}

@Configuration
class ListenerConfiguration {

    @Bean
    OwnListener own() {
        return new OwnListener();
    }

    @Bean
    PlainListener plain() {
        return new PlainListener();
    }
}

@SpringJUnitConfig(ListenerConfiguration.class)
class ListenerFirstRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        context.publishEvent(new Told("told"));
    }
}

@SpringJUnitConfig(ListenerConfiguration.class)
class ListenerSecondRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        context.publishEvent(new Told("told"));
    }
}

@SpringJUnitConfig(ListenerConfiguration.class)
class ListenerThirdRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        context.publishEvent(new Told("told"));
    }
}

class OwnServlet extends HttpServlet {

    private static final long serialVersionUID = 1;

    @Override
    public void init() {
        Chosen.servlet();
    }
}

class OwnFilter implements Filter {

    @Override
    public void init(FilterConfig config) {
        Chosen.filter();
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        Used.filtered();
        chain.doFilter(request, response);
    }
}

/** Stands for a servlet container that initializes a servlet and a filter at the first request. */
class Lazily {

    private final OwnServlet servlet = new OwnServlet();
    private final OwnFilter filter = new OwnFilter();
    private boolean ready;

    synchronized void request() throws IOException, ServletException {
        if (!ready) {
            servlet.init(new MockServletConfig());
            filter.init(new MockFilterConfig());
            ready = true;
        }
        filter.doFilter(new MockHttpServletRequest(), new MockHttpServletResponse(), new MockFilterChain());
    }
}

@Configuration
class ServletConfiguration {

    @Bean
    Lazily lazily() {
        return new Lazily();
    }
}

@SpringJUnitConfig(ServletConfiguration.class)
class ServletFirstRecorded {

    @Autowired
    Lazily lazily;

    @Test
    void test() throws Exception {
        lazily.request();
    }
}

@SpringJUnitConfig(ServletConfiguration.class)
class ServletSecondRecorded {

    @Autowired
    Lazily lazily;

    @Test
    void test() throws Exception {
        lazily.request();
    }
}

@JsonSerialize(using = OwnSerializer.class)
@JsonDeserialize(using = OwnDeserializer.class)
record Amount(int cents) {
}

/** Jackson makes one serializer for a type and keeps it. */
class OwnSerializer extends ValueSerializer<Amount> {

    private final int factor = Chosen.serializer();

    @Override
    public void serialize(Amount value, JsonGenerator generator, SerializationContext context) {
        generator.writeNumber(value.cents() * factor + Used.written());
    }
}

class OwnDeserializer extends ValueDeserializer<Amount> {

    private final int factor = Chosen.deserializer();

    @Override
    public Amount deserialize(JsonParser parser, DeserializationContext context) {
        return new Amount(parser.getIntValue() * factor - Used.read());
    }
}

@Configuration
class JsonConfiguration {

    @Bean
    JsonMapper mapper() {
        return JsonMapper.builder().build();
    }
}

@SpringJUnitConfig(JsonConfiguration.class)
class JsonFirstRecorded {

    @Autowired
    JsonMapper mapper;

    @Test
    void test() {
        assertEquals("6", mapper.writeValueAsString(new Amount(5)));
        assertEquals(new Amount(5), mapper.readValue("6", Amount.class));
    }
}

@SpringJUnitConfig(JsonConfiguration.class)
class JsonSecondRecorded {

    @Autowired
    JsonMapper mapper;

    @Test
    void test() {
        assertEquals("8", mapper.writeValueAsString(new Amount(7)));
        assertEquals(new Amount(7), mapper.readValue("8", Amount.class));
    }
}

/** A contract of a library that the recorder knows nothing about. */
class OwnKeys implements KeyGenerator {

    @Override
    public Object generate(Object target, Method method, Object... parameters) {
        return Chosen.key();
    }
}

class LoneKeys implements KeyGenerator {

    @Override
    public Object generate(Object target, Method method, Object... parameters) {
        return Used.alone();
    }
}

class FailingKeys implements KeyGenerator {

    @Override
    public Object generate(Object target, Method method, Object... parameters) {
        throw new IllegalStateException("No key");
    }
}

/** An interface of the JDK: whoever keeps the result holds the object that has it. */
class ByLength implements Comparator<String> {

    @Override
    public int compare(String left, String right) {
        return Used.compared() + Integer.compare(left.length(), right.length());
    }
}

/** Stands for a library that asks once and keeps the answer. */
class Memo {

    private final KeyGenerator keys = new OwnKeys();
    private Object value;

    synchronized Object value() {
        if (value == null) {
            value = keys.generate(this, null);
        }
        return value;
    }
}

@Configuration
class CallbackConfiguration {

    @Bean
    Memo memo() {
        return new Memo();
    }
}

@SpringJUnitConfig(CallbackConfiguration.class)
class CallbackFirstRecorded {

    @Autowired
    Memo memo;

    @Test
    void test() {
        assertEquals("key", memo.value());
        assertEquals(-1, new ByLength().compare("a", "bb"));
        KeyGenerator failing = new FailingKeys();
        assertThrows(IllegalStateException.class, () -> failing.generate(this, null));
        assertEquals("after", Used.after());
    }
}

@SpringJUnitConfig(CallbackConfiguration.class)
class CallbackSecondRecorded {

    @Autowired
    Memo memo;

    @Test
    void test() {
        assertEquals("key", memo.value());
        assertEquals("after", Used.after());
    }
}

/** No context and nothing else that is kept: a library that this class calls ends with it. */
class CallbackAloneRecorded {

    @Test
    void test() {
        assertEquals("alone", new LoneKeys().generate(this, null));
    }
}

/** A context that test classes share without the help of Spring: no class but the first one starts anything. */
final class SharedMemo {

    private static ConfigurableApplicationContext context;

    private SharedMemo() {
    }

    static synchronized Memo memo() {
        if (context == null) {
            context = new AnnotationConfigApplicationContext(CallbackConfiguration.class);
        }
        return context.getBean(Memo.class);
    }
}

class MemoStartRecorded {

    @Test
    void test() {
        assertNotNull(SharedMemo.memo());
    }
}

class MemoFirstRecorded {

    @Test
    void test() {
        assertEquals("key", SharedMemo.memo().value());
    }
}

class MemoSecondRecorded {

    @Test
    void test() {
        assertEquals("key", SharedMemo.memo().value());
    }
}

/** Spring asks a factory bean whether its object is a singleton before it knows that it will not keep the object. */
class AskedPieceFactory implements FactoryBean<StringBuilder> {

    @Override
    public boolean isSingleton() {
        return Chosen.asked().isEmpty();
    }

    @Override
    public StringBuilder getObject() {
        return new StringBuilder(Used.piece());
    }

    @Override
    public Class<?> getObjectType() {
        return StringBuilder.class;
    }
}

@Configuration
class AskedPieceConfiguration {

    @Bean
    @Scope("prototype")
    AskedPieceFactory piece() {
        return new AskedPieceFactory();
    }
}

@SpringJUnitConfig(AskedPieceConfiguration.class)
class AskedPieceRecorded {

    @Autowired
    ApplicationContext context;

    @Test
    void test() {
        assertNotSame(context.getBean("piece"), context.getBean("piece"));
    }
}

/** A constraint with a validator of the project. */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = OwnValidator.class)
@interface Brief {

    String message() default "too long";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    int max();
}

/** Hibernate Validator creates and initializes it once for a constraint, and asks it each time. */
class OwnValidator implements ConstraintValidator<Brief, String> {

    private int max;

    @Override
    public void initialize(Brief constraint) {
        max = constraint.max() + Chosen.limit();
    }

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        return value.length() <= max && Used.valid();
    }
}

class Label {

    @Brief(max = 3)
    final String text;

    Label(String text) {
        this.text = text;
    }
}

@Configuration
class ValidatorConfiguration {

    @Bean
    LocalValidatorFactoryBean validator() {
        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.setMessageInterpolator(new ParameterMessageInterpolator());
        return validator;
    }
}

@SpringJUnitConfig(ValidatorConfiguration.class)
class ValidatorFirstRecorded {

    @Test
    void test(@Autowired Validator validator) {
        assertEquals(1, validator.validate(new Label("long")).size());
        assertEquals(0, validator.validate(new Label("ok")).size());
    }
}

@SpringJUnitConfig(ValidatorConfiguration.class)
class ValidatorSecondRecorded {

    @Test
    void test(@Autowired Validator validator) {
        assertEquals(1, validator.validate(new Label("long")).size());
        assertEquals(0, validator.validate(new Label("ok")).size());
    }
}

/** What a library has a bean factory make by class, to keep it: a validator, a converter of the JPA, a job. */
class Tool {

    private final String name = Chosen.tool();

    String work() {
        return name + " at " + Used.work();
    }
}

/** Stands for the library. */
class Workshop {

    private final AutowireCapableBeanFactory factory;
    private Tool tool;

    Workshop(AutowireCapableBeanFactory factory) {
        this.factory = factory;
    }

    synchronized Tool tool() {
        if (tool == null) {
            tool = factory.createBean(Tool.class);
        }
        return tool;
    }
}

@Configuration
class CreatedConfiguration {

    @Bean
    Workshop workshop(AutowireCapableBeanFactory factory) {
        return new Workshop(factory);
    }
}

@SpringJUnitConfig(CreatedConfiguration.class)
class CreatedFirstRecorded {

    @Test
    void test(@Autowired Workshop workshop) {
        assertEquals("tool at work", workshop.tool().work());
    }
}

@SpringJUnitConfig(CreatedConfiguration.class)
class CreatedSecondRecorded {

    @Test
    void test(@Autowired Workshop workshop) {
        assertEquals("tool at work", workshop.tool().work());
    }
}

interface Greeter {

    String greet();
}

class PlainGreeter implements Greeter {

    @Override
    public String greet() {
        return Used.greeted();
    }
}

/** A proxy asks once for each method whether the advice applies, and remembers the answer. */
class OwnPointcut extends StaticMethodMatcherPointcut {

    @Override
    public boolean matches(Method method, Class<?> targetClass) {
        return Chosen.advised();
    }
}

/** Runs for each call, around all that the method does. */
class OwnAdvice implements MethodInterceptor {

    @Override
    public Object invoke(MethodInvocation invocation) throws Throwable {
        return Used.around() + invocation.proceed();
    }
}

/** A proxy in a static field. No context is involved. */
final class Advised {

    static final Greeter GREETER = greeter();

    private Advised() {
    }

    private static Greeter greeter() {
        ProxyFactory factory = new ProxyFactory(new PlainGreeter());
        factory.addAdvisor(new DefaultPointcutAdvisor(new OwnPointcut(), new OwnAdvice()));
        return (Greeter) factory.getProxy();
    }
}

class AdviceFirstRecorded {

    @Test
    void test() {
        assertEquals("around greeted", Advised.GREETER.greet());
    }
}

class AdviceSecondRecorded {

    @Test
    void test() {
        assertEquals("around greeted", Advised.GREETER.greet());
    }
}
