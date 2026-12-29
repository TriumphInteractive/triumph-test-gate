package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Holds each entry of {@link Callbacks#EACH_TIME} against the class files of the libraries of both lanes: the type
 * declares the method, the class that is named here asks it, and no class that asks keeps the answer in a way that
 * {@link ContractCallers} can see. What that scan cannot see is said there. It is a net below the reading of the code
 * of the callers, not a proof.
 */
class EachTimeContractsTest {

    private static final List<String> LANES = List.of("contract.libraries", "contract.nextLibraries");
    private static final String SPRING = "org/springframework/";
    private static final String SECURITY = SPRING + "security/";
    private static final String SERVER = SECURITY + "web/server/";
    private static final String REACTIVE = SPRING + "web/reactive/";

    /** For each contract a class of the libraries that asks it, in both lanes. */
    private static final Map<String, String> ASKED_BY = new TreeMap<>();

    static {
        asked("groovy/lang/GroovyShell", "groovy/lang/Script", "run");
        asked(SPRING + "beans/factory/support/FactoryBeanRegistrySupport", SPRING + "beans/factory/FactoryBean",
                "getObject");
        asked(SPRING + "core/convert/support/GenericConversionService$ConverterAdapter",
                SPRING + "core/convert/converter/Converter", "convert");
        asked(SPRING + "core/convert/support/ConversionUtils", SPRING + "core/convert/converter/GenericConverter",
                "convert");
        asked(SPRING + "web/method/support/HandlerMethodArgumentResolverComposite",
                SPRING + "web/method/support/HandlerMethodArgumentResolver", "resolveArgument");
        asked(SPRING + "web/method/support/HandlerMethodReturnValueHandlerComposite",
                SPRING + "web/method/support/HandlerMethodReturnValueHandler", "supportsReturnType");
        String mvc = SPRING + "web/servlet/mvc/method/annotation/";
        String argumentResolver = mvc + "AbstractMessageConverterMethodArgumentResolver";
        String processor = mvc + "AbstractMessageConverterMethodProcessor";
        for (String converter : List.of("HttpMessageConverter", "GenericHttpMessageConverter",
                "SmartHttpMessageConverter")) {
            asked(argumentResolver, SPRING + "http/converter/" + converter, "canRead");
            asked(processor, SPRING + "http/converter/" + converter, "canWrite");
        }
        asked(argumentResolver, SPRING + "http/converter/HttpMessageConverter", "read");
        asked(argumentResolver, SPRING + "http/converter/SmartHttpMessageConverter", "read");
        asked(SPRING + "web/client/HttpMessageConverterExtractor",
                SPRING + "http/converter/GenericHttpMessageConverter", "read");
        String converter = SPRING + "http/converter/AbstractHttpMessageConverter";
        asked(converter, converter, "supports", "canRead", "canWrite", "readInternal", "getDefaultContentType",
                "getContentLength");
        asked(SPRING + "jdbc/core/RowMapperResultSetExtractor", SPRING + "jdbc/core/RowMapper", "mapRow");
        asked(SPRING + "jdbc/core/JdbcTemplate", SPRING + "jdbc/core/ResultSetExtractor", "extractData");
        asked(SPRING + "jdbc/core/JdbcTemplate", SPRING + "jdbc/core/ConnectionCallback", "doInConnection");
        asked(SPRING + "jdbc/core/JdbcTemplate", SPRING + "jdbc/core/StatementCallback", "doInStatement");
        asked(SPRING + "jdbc/core/JdbcTemplate", SPRING + "jdbc/core/PreparedStatementCallback",
                "doInPreparedStatement");
        asked(SPRING + "jdbc/core/JdbcTemplate", SPRING + "jdbc/core/CallableStatementCallback",
                "doInCallableStatement");
        asked(SPRING + "jdbc/core/JdbcTemplate", SPRING + "jdbc/core/PreparedStatementCreator",
                "createPreparedStatement");
        asked(SPRING + "jdbc/core/JdbcTemplate", SPRING + "jdbc/core/CallableStatementCreator",
                "createCallableStatement");
        asked(SPRING + "transaction/support/TransactionTemplate", SPRING + "transaction/support/TransactionCallback",
                "doInTransaction");
        asked(SPRING + "transaction/reactive/TransactionalOperatorImpl",
                SPRING + "transaction/reactive/TransactionCallback", "doInTransaction");
        asked("com/fasterxml/jackson/databind/ObjectMapper", "com/fasterxml/jackson/databind/JsonDeserializer",
                "deserialize");
        asked("tools/jackson/databind/ObjectMapper", "tools/jackson/databind/ValueDeserializer", "deserialize");
        asked("org/hibernate/validator/internal/engine/constraintvalidation/ConstraintTree",
                "jakarta/validation/ConstraintValidator", "isValid");
        asked(SPRING + "aop/framework/ReflectiveMethodInvocation", "org/aopalliance/intercept/MethodInterceptor",
                "invoke");
        asked(SPRING + "web/server/handler/DefaultWebFilterChain", SPRING + "web/server/WebFilter", "filter");
        asked(SPRING + "web/server/handler/DefaultWebFilterChain", SPRING + "web/server/WebHandler", "handle");
        asked(SPRING + "web/server/handler/ExceptionHandlingWebHandler", SPRING + "web/server/WebExceptionHandler",
                "handle");
        asked(REACTIVE + "function/server/support/HandlerFunctionAdapter", REACTIVE + "function/server/HandlerFunction",
                "handle");
        // The default methods of these two apply the filter: the classes around them hold what those return.
        asked(REACTIVE + "function/server/HandlerFilterFunction", REACTIVE + "function/server/HandlerFilterFunction",
                "filter");
        asked(REACTIVE + "function/client/ExchangeFilterFunction", REACTIVE + "function/client/ExchangeFilterFunction",
                "filter");
        asked(REACTIVE + "result/method/HandlerMethodArgumentResolverComposite",
                REACTIVE + "result/method/HandlerMethodArgumentResolver", "resolveArgument");
        asked(REACTIVE + "result/method/SyncHandlerMethodArgumentResolver",
                REACTIVE + "result/method/SyncHandlerMethodArgumentResolver", "resolveArgumentValue");
        String messaging = SPRING + "messaging/handler/invocation/reactive/";
        asked(messaging + "HandlerMethodArgumentResolverComposite", messaging + "HandlerMethodArgumentResolver",
                "resolveArgument");
        asked(messaging + "SyncHandlerMethodArgumentResolver", messaging + "SyncHandlerMethodArgumentResolver",
                "resolveArgumentValue");
        asked(REACTIVE + "DispatcherHandler", REACTIVE + "HandlerResultHandler", "supports", "handleResult");
        asked(REACTIVE + "DispatcherHandler", REACTIVE + "HandlerAdapter", "supports", "handle");
        asked(REACTIVE + "DispatcherHandler", REACTIVE + "HandlerMapping", "getHandler");
        asked(REACTIVE + "DispatcherHandler", REACTIVE + "DispatchExceptionHandler", "handleError");
        asked(REACTIVE + "socket/adapter/StandardWebSocketHandlerAdapter", REACTIVE + "socket/WebSocketHandler",
                "handle");
        String advice = REACTIVE + "result/method/annotation/ResponseEntityExceptionHandler";
        asked(advice, advice, "handleMethodNotAllowedException", "handleNotAcceptableStatusException",
                "handleUnsupportedMediaTypeStatusException", "handleMissingRequestValueException",
                "handleUnsatisfiedRequestParameterException", "handleWebExchangeBindException",
                "handleHandlerMethodValidationException", "handleServerWebInputException",
                "handleResponseStatusException", "handleServerErrorException", "handleErrorResponseException",
                "handleMethodValidationException", "handleExceptionInternal", "createResponseEntity",
                "createProblemDetail");
        asked(REACTIVE + "function/BodyExtractors", SPRING + "http/codec/HttpMessageReader", "read");
        asked(REACTIVE + "result/method/annotation/AbstractMessageReaderArgumentResolver",
                SPRING + "http/codec/HttpMessageReader", "readMono");
        asked(REACTIVE + "result/method/annotation/AbstractMessageWriterResultHandler",
                SPRING + "http/codec/HttpMessageWriter", "write");
        asked(SPRING + "http/codec/DecoderHttpMessageReader", SPRING + "core/codec/Decoder", "decode", "decodeToMono");
        asked(SPRING + "http/codec/EncoderHttpMessageWriter", SPRING + "core/codec/Encoder", "encode");
        String authentication = SERVER + "authentication/";
        asked(authentication + "AuthenticationWebFilter", authentication + "ServerAuthenticationConverter", "convert");
        asked(authentication + "AuthenticationWebFilter", authentication + "ServerAuthenticationSuccessHandler",
                "onAuthenticationSuccess");
        asked(authentication + "AuthenticationWebFilter", authentication + "ServerAuthenticationFailureHandler",
                "onAuthenticationFailure");
        asked(SERVER + "authorization/ExceptionTranslationWebFilter", SERVER + "ServerAuthenticationEntryPoint",
                "commence");
        asked(SERVER + "authorization/ExceptionTranslationWebFilter",
                SERVER + "authorization/ServerAccessDeniedHandler", "handle");
        asked(authentication + "logout/LogoutWebFilter", authentication + "logout/ServerLogoutHandler", "logout");
        asked(authentication + "logout/LogoutWebFilter", authentication + "logout/ServerLogoutSuccessHandler",
                "onLogoutSuccess");
        asked(SERVER + "MatcherSecurityWebFilterChain", SERVER + "util/matcher/ServerWebExchangeMatcher", "matches");
        // The default method verify asks authorize.
        asked(SECURITY + "authorization/ReactiveAuthorizationManager",
                SECURITY + "authorization/ReactiveAuthorizationManager", "authorize");
        asked(SERVER + "authorization/AuthorizationWebFilter", SECURITY + "authorization/ReactiveAuthorizationManager",
                "verify");
        asked(SECURITY + "authentication/UserDetailsRepositoryReactiveAuthenticationManager",
                SECURITY + "core/userdetails/ReactiveUserDetailsService", "findByUsername");
        asked(authentication + "AuthenticationWebFilter", SECURITY + "authentication/ReactiveAuthenticationManager",
                "authenticate");
        asked(SERVER + "context/ReactorContextWebFilter", SERVER + "context/ServerSecurityContextRepository", "load");
        asked(authentication + "AuthenticationWebFilter", SERVER + "context/ServerSecurityContextRepository", "save");
        asked(SPRING + "data/auditing/ReactiveAuditingHandler", SPRING + "data/domain/ReactiveAuditorAware",
                "getCurrentAuditor");
        asked(SPRING + "web/servlet/HandlerExecutionChain", SPRING + "web/servlet/HandlerInterceptor", "preHandle");
        asked(SPRING + "web/servlet/DispatcherServlet", SPRING + "web/servlet/HandlerExceptionResolver",
                "resolveException");
        asked(SPRING + "web/filter/OncePerRequestFilter", SPRING + "web/filter/OncePerRequestFilter", "shouldNotFilter");
        asked("org/grails/plugins/web/interceptors/GrailsInterceptorHandlerInterceptorAdapter$Phase",
                "grails/artefact/Interceptor", "before", "after");
    }

    /**
     * What the scan reports for the list, and why the entry stays. Each line was read in the code of both lanes.
     */
    private static final Map<String, String> EXAMINED = new TreeMap<>();

    static {
        String factoryBean = ", after it asked " + SPRING + "beans/factory/FactoryBean#getObject";
        EXAMINED.put(SPRING + "beans/factory/support/FactoryBeanRegistrySupport.getObjectFromFactoryBean puts it into"
                + " a collection of a field, with put" + factoryBean,
                "The object of a factory bean that is a singleton. Operation.OBJECT observes this call, asks Spring"
                        + " whether it keeps the object, and opens a keep window then.");
        String configuration = SECURITY + "config/annotation/authentication/configuration/AuthenticationConfiguration";
        EXAMINED.put(configuration + ".getAuthenticationManager writes it to the field " + configuration
                + ".authenticationManager" + factoryBean,
                "The factory bean is a ProxyFactoryBean that this method made itself, not one of the project.");
        String readMono = ", after it asked " + SPRING + "http/codec/HttpMessageReader#readMono";
        for (String exchange : List.of(SPRING + "web/server/adapter/DefaultServerWebExchange",
                REACTIVE + "function/server/DefaultServerRequestBuilder$DelegatingServerWebExchange")) {
            for (String data : List.of("FormData", "MultipartData")) {
                String reason = "An exchange keeps the form data of its own request, so that a second reader of the"
                        + " same request gets it. An exchange is made for one request and is not used after it.";
                EXAMINED.put(exchange + ".init" + data + " makes a publisher of it that remembers, with cache"
                        + readMono, reason);
                EXAMINED.put(exchange + ".<init> writes it to the field " + exchange + "."
                        + Character.toLowerCase(data.charAt(0)) + data.substring(1) + "Mono" + readMono, reason);
            }
        }
    }

    private record Lane(List<File> jars, ContractCallers callers, ContractCallers.Report report) {
    }

    private static final Map<String, Lane> READ = new HashMap<>();

    private static void asked(String by, String type, String... methods) {
        for (String method : methods) {
            assertEquals(null, ASKED_BY.put(type + "#" + method, by), type + "#" + method);
        }
    }

    /** The entries that name a type and a method. The others are for code that a compiler writes. */
    private static List<String> contracts() {
        return Callbacks.EACH_TIME.stream().filter(entry -> !entry.contains("*")).toList();
    }

    private static synchronized Lane lane(String property) throws IOException {
        Lane lane = READ.get(property);
        if (lane == null) {
            List<File> jars = Stream.of(System.getProperty(property).split(File.pathSeparator)).map(File::new)
                    .toList();
            ContractCallers callers = new ContractCallers(jars);
            lane = new Lane(jars, callers, callers.scan(contracts()));
            READ.put(property, lane);
        }
        return lane;
    }

    @Test
    void everyContractIsDeclaredByItsTypeAndAskedByTheClassThatIsNamedForIt() throws Exception {
        assertEquals(new TreeSet<>(contracts()), ASKED_BY.keySet(),
                "each entry has the class that asks it, and no other");
        for (String property : LANES) {
            Lane lane = lane(property);
            List<String> problems = new ArrayList<>();
            lane.report.missing()
                    .forEach(contract -> problems.add(contract + " is not a method that can be overridden"));
            for (String entry : Callbacks.EACH_TIME) {
                String type = entry.substring(0, entry.indexOf('#'));
                if (entry.contains("*") && !type.equals("*") && lane.callers.file(type) == null) {
                    problems.add(type + " is not in the libraries");
                }
            }
            for (String contract : contracts()) {
                String by = ASKED_BY.get(contract);
                if (lane.report.callers().getOrDefault(contract, Set.of()).stream()
                        .noneMatch(caller -> caller.startsWith(by + "."))) {
                    problems.add(contract + " is not asked by " + by);
                }
            }
            assertEquals(List.of(), problems, property);
        }
    }

    @Test
    void noClassThatAsksKeepsTheAnswerExceptWhereThatWasExamined() throws Exception {
        for (String property : LANES) {
            Lane lane = lane(property);

            assertEquals(String.join("\n", EXAMINED.keySet()), String.join("\n", lane.report.keeps()), property);
            assertEquals(Set.of(), lane.report.unread(), property);
        }
    }

    /**
     * An entry counts only if the method has no other declaration in a library that is not on the list: a class that
     * implements the contract directly must have no callback left for it. The contracts that were refused are the
     * control.
     */
    @Test
    void anEntryTakesTheMethodOutOfTheCallbacksOfAClassThatImplementsTheContract() throws Exception {
        List<String> refused = List.of(SPRING + "core/codec/Encoder#encodeValue",
                SECURITY + "core/userdetails/UserDetailsService#loadUserByUsername",
                SPRING + "beans/factory/FactoryBean#getObjectType",
                SPRING + "web/method/support/HandlerMethodArgumentResolver#supportsParameter",
                SPRING + "http/converter/HttpMessageConverter#getSupportedMediaTypes",
                SPRING + "http/codec/HttpMessageReader#canRead", SPRING + "core/codec/Decoder#canDecode");
        for (String property : LANES) {
            Lane lane = lane(property);
            URL[] urls = new URL[lane.jars.size()];
            for (int i = 0; i < urls.length; i++) {
                urls[i] = lane.jars.get(i).toURI().toURL();
            }
            try (URLClassLoader loader = new URLClassLoader(urls, ClassLoader.getPlatformClassLoader())) {
                Callbacks callbacks = new Callbacks(new ProjectClasses(List.of()));
                Map<String, Set<String>> left = new TreeMap<>();
                for (String contract : contracts()) {
                    Set<String> found = callbacks.of(implementer(lane.callers, contract), loader);
                    if (!found.isEmpty()) {
                        left.put(contract, found);
                    }
                }
                assertEquals(Map.of(), left, property);
                for (String contract : refused) {
                    assertEquals(1, callbacks.of(implementer(lane.callers, contract), loader).size(),
                            property + " " + contract);
                }
            }
        }
    }

    /** A class of a project that implements the contract and declares its method, with every descriptor it has. */
    private static byte[] implementer(ContractCallers callers, String contract) {
        String type = contract.substring(0, contract.indexOf('#'));
        String method = contract.substring(contract.indexOf('#') + 1);
        Set<String> descriptors = callers.declared(type, method);
        assertTrue(!descriptors.isEmpty(), contract);
        boolean isInterface = (new ClassReader(callers.file(type)).getAccess() & Opcodes.ACC_INTERFACE) != 0;
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "app/Implementer", null, isInterface ? "java/lang/Object" : type,
                isInterface ? new String[] {type} : null);
        // One descriptor at a time would do for the list. The control needs a single method.
        String descriptor = descriptors.stream().filter(candidate -> !candidate.endsWith(")V")).findFirst()
                .orElseThrow(() -> new AssertionError(contract + " returns nothing"));
        MethodVisitor code = writer.visitMethod(Opcodes.ACC_PUBLIC, method, descriptor, null, null);
        code.visitCode();
        code.visitInsn(Opcodes.ACONST_NULL);
        code.visitInsn(Opcodes.ATHROW);
        code.visitMaxs(1, Type.getArgumentsAndReturnSizes(descriptor) >> 2);
        code.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** What the scan finds in the libraries for contracts that are not on the list, in the ways it knows. */
    @Test
    void theScanFindsWhatSpringKeepsOfContractsThatAreNotOnTheList() throws Exception {
        for (String property : LANES) {
            Set<String> keeps = lane(property).callers.scan(List.of(SPRING + "beans/factory/ObjectFactory#getObject",
                    SPRING + "context/MessageSource#getMessage")).keeps();

            assertTrue(keeps.contains(SPRING + "beans/factory/support/DefaultSingletonBeanRegistry.getSingleton puts it"
                    + " into a collection of a field, with put, after it asked " + SPRING
                    + "beans/factory/ObjectFactory#getObject"), property + " " + keeps);
            assertTrue(keeps.contains(SPRING + "web/method/HandlerMethod.evaluateResponseStatus writes it to the field "
                    + SPRING + "web/method/HandlerMethod.responseStatusReason, after it asked " + SPRING
                    + "context/MessageSource#getMessage"), property + " " + keeps);
        }
    }

    interface Asked {

        Object answer();
    }

    static class InAField {

        private Object kept;

        void ask(Asked asked) {
            kept = asked.answer();
        }
    }

    static class InAMap {

        private final Map<String, Object> kept = new HashMap<>();

        void ask(Asked asked) {
            kept.put("key", asked.answer());
        }
    }

    static class Computed {

        private final Map<String, Object> kept = new ConcurrentHashMap<>();

        Object ask(Asked asked) {
            return kept.computeIfAbsent("key", key -> asked.answer());
        }
    }

    static class ThroughAMethod {

        private Object kept;

        private Object get(Asked asked) {
            return asked.answer();
        }

        void ask(Asked asked) {
            kept = get(asked);
        }
    }

    static class InAnOptional {

        private Optional<Object> kept;

        void ask(Asked asked) {
            kept = Optional.ofNullable(asked.answer());
        }
    }

    interface AskedLater {

        CompletableFuture<Object> answer();
    }

    static class InAFunction {

        private final Map<String, Object> kept = new ConcurrentHashMap<>();

        CompletableFuture<Void> ask(AskedLater asked, String key) {
            return asked.answer().thenAccept(answer -> kept.put(key, answer));
        }
    }

    static class InACapturedMap {

        private final Map<String, Object> field = new ConcurrentHashMap<>();

        CompletableFuture<Void> ask(AskedLater asked) {
            Map<String, Object> kept = field;
            return asked.answer().thenAccept(answer -> kept.put("key", answer));
        }
    }

    static class ByAMethodReference {

        private Object kept;

        CompletableFuture<Void> ask(AskedLater asked) {
            return asked.answer().thenApply(this::same).thenAccept(this::keep);
        }

        private Object same(Object answer) {
            return answer;
        }

        private void keep(Object answer) {
            kept = answer;
        }
    }

    static class ByAnArgument {

        private Object kept;

        void ask(Asked asked) {
            keep(0L, same(asked.answer()));
        }

        private static Object same(Object answer) {
            return answer;
        }

        private void keep(long time, Object answer) {
            kept = answer;
        }
    }

    static class InAReference {

        private final AtomicReference<Object> kept = new AtomicReference<>();

        void ask(Asked asked) {
            kept.compareAndSet(null, asked.answer());
        }
    }

    static class InAnArray {

        private final Object[] kept = new Object[1];

        void ask(Asked asked) {
            kept[0] = asked.answer();
        }
    }

    /** Not seen, as {@link ContractCallers} says: the map comes from a method. */
    static class BehindAMethod {

        private final Map<String, Object> kept = new HashMap<>();

        private Map<String, Object> kept() {
            return kept;
        }

        void ask(Asked asked) {
            kept().put("key", asked.answer());
        }
    }

    /** Gives an answer to a method that hands back what it gets, and keeps what the same method makes of a text. */
    static class HandsBack {

        private Object kept;

        Object ask(Asked asked) {
            kept = same("text");
            return same(asked.answer());
        }

        private static Object same(Object value) {
            return value;
        }
    }

    /** Keeps the question, not an answer. */
    static class AsksEachTime {

        private Supplier<Object> later;

        void set(Asked asked) {
            later = asked::answer;
        }

        Object ask() {
            return later.get();
        }
    }

    static class PassesOn {

        Object ask(Asked asked) {
            return asked.answer();
        }
    }

    static class KeepsSomethingElse {

        private String kept;
        private final List<String> texts = new ArrayList<>();

        void ask(Asked asked) {
            Object answer = asked.answer();
            kept = "asked";
            texts.add("asked " + answer);
        }
    }

    /** The scan itself, on classes of this test: what it reports, and what it leaves alone. */
    @Test
    void theScanReportsAnAnswerInAFieldOrInACollectionAndNotAQuestionThatIsKept(@TempDir Path directory)
            throws Exception {
        List<Class<?>> classes = List.of(Asked.class, InAField.class, InAMap.class, Computed.class,
                ThroughAMethod.class, InAnOptional.class, AsksEachTime.class, PassesOn.class, KeepsSomethingElse.class,
                AskedLater.class, InAFunction.class, InACapturedMap.class, ByAMethodReference.class,
                ByAnArgument.class, InAReference.class, InAnArray.class, BehindAMethod.class, HandsBack.class);
        Map<String, byte[]> files = new TreeMap<>();
        for (Class<?> type : classes) {
            files.put(type.getName().replace('.', '/') + ".class", classFile(type));
        }
        String prefix = getClass().getName().replace('.', '/') + "$";
        String contract = prefix + "Asked#answer";

        ContractCallers.Report report = new ContractCallers(List.of(jar(directory, files))).scan(List.of(contract,
                prefix + "AskedLater#answer", prefix + "Asked#other", prefix + "Missing#answer"));

        assertEquals(Set.of(prefix + "Asked#other", prefix + "Missing#answer"), report.missing());
        assertEquals(Set.of(), report.unread());
        assertEquals(Set.of("InAField.ask writes it to the field " + prefix + "InAField.kept",
                "InAMap.ask puts it into a collection of a field, with put",
                "Computed.ask puts it into a collection of a field, with computeIfAbsent",
                "ThroughAMethod.ask writes it to the field " + prefix + "ThroughAMethod.kept",
                "InAnOptional.ask writes it to the field " + prefix + "InAnOptional.kept",
                "InAFunction.ask puts it into a collection of a field, with put",
                "InACapturedMap.ask puts it into a collection of a field, with put",
                "ByAMethodReference.keep writes it to the field " + prefix + "ByAMethodReference.kept",
                "ByAnArgument.keep writes it to the field " + prefix + "ByAnArgument.kept",
                "InAReference.ask puts it into a reference of a field, with compareAndSet",
                "InAnArray.ask puts it into an array of a field"),
                report.keeps().stream().map(line -> line.substring(prefix.length(), line.indexOf(", after it asked")))
                        .collect(Collectors.toSet()));
        Set<String> callers = report.callers().get(contract);
        assertTrue(callers.containsAll(Set.of(prefix + "AsksEachTime.set", prefix + "PassesOn.ask",
                prefix + "KeepsSomethingElse.ask")), callers.toString());
    }

    interface AskedText {

        String text();
    }

    /** What {@code first} returns is known to come from the second contract only after its own callers were read. */
    static class FromTwoContracts {

        private Object kept;

        void ask(Asked asked, AskedText text) {
            kept = first(asked, text);
        }

        private Object first(Asked asked, AskedText text) {
            return asked == null ? second(text) : asked.answer();
        }

        private Object second(AskedText text) {
            return third(text);
        }

        private Object third(AskedText text) {
            return text.text();
        }
    }

    @Test
    void aFindingNamesEveryContractWhoseAnswerIsKept(@TempDir Path directory) throws Exception {
        String prefix = getClass().getName().replace('.', '/') + "$";
        Map<String, byte[]> files = new TreeMap<>();
        for (Class<?> type : List.of(Asked.class, AskedText.class, FromTwoContracts.class)) {
            files.put(type.getName().replace('.', '/') + ".class", classFile(type));
        }

        assertEquals(Set.of(prefix + "FromTwoContracts.ask writes it to the field " + prefix
                + "FromTwoContracts.kept, after it asked " + prefix + "Asked#answer and " + prefix + "AskedText#text"),
                new ContractCallers(List.of(jar(directory, files))).scan(List.of(prefix + "Asked#answer",
                        prefix + "AskedText#text")).keeps());
    }

    /** The class file for Java 21 keeps the answer, the one for older versions does not. */
    @Test
    void theScanReadsTheClassFilesOfAMultiReleaseJar(@TempDir Path directory) throws Exception {
        Map<String, byte[]> files = Map.of("lib/Asked.class", contract(),
                "lib/Caller.class", caller(false, false),
                "META-INF/versions/21/lib/Caller.class", caller(true, false));

        assertEquals(Set.of("lib/Caller.ask writes it to the static field lib/Caller.kept, after it asked "
                + "lib/Asked#answer"), new ContractCallers(List.of(jar(directory, files)))
                .scan(List.of("lib/Asked#answer")).keeps());
    }

    @Test
    void aMethodWhoseCodeCannotBeFollowedIsReportedAlsoIfItFailsBeforeItAsks(@TempDir Path directory)
            throws Exception {
        Map<String, byte[]> files = Map.of("lib/Asked.class", contract(), "lib/Caller.class", caller(true, true));

        ContractCallers.Report report = new ContractCallers(List.of(jar(directory, files)))
                .scan(List.of("lib/Asked#answer"));

        assertEquals(Set.of("lib/Caller.ask(Llib/Asked;)V"), report.unread());
        assertEquals(Set.of(), report.keeps());
    }

    private static byte[] contract() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE, "lib/Asked",
                null, "java/lang/Object", null);
        writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, "answer", "()Ljava/lang/Object;", null, null)
                .visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** @param broken takes a value from the empty stack before it asks */
    private static byte[] caller(boolean keeps, boolean broken) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "lib/Caller", null, "java/lang/Object", null);
        writer.visitField(Opcodes.ACC_STATIC, "kept", "Ljava/lang/Object;", null, null).visitEnd();
        MethodVisitor code = writer.visitMethod(Opcodes.ACC_STATIC, "ask", "(Llib/Asked;)V", null, null);
        code.visitCode();
        if (broken) {
            code.visitInsn(Opcodes.POP);
        }
        code.visitVarInsn(Opcodes.ALOAD, 0);
        code.visitMethodInsn(Opcodes.INVOKEINTERFACE, "lib/Asked", "answer", "()Ljava/lang/Object;", true);
        if (keeps) {
            code.visitFieldInsn(Opcodes.PUTSTATIC, "lib/Caller", "kept", "Ljava/lang/Object;");
        } else {
            code.visitInsn(Opcodes.POP);
        }
        code.visitInsn(Opcodes.RETURN);
        code.visitMaxs(1, 1);
        code.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static byte[] classFile(Class<?> type) throws IOException {
        try (InputStream in = type.getResourceAsStream('/' + type.getName().replace('.', '/') + ".class")) {
            return in.readAllBytes();
        }
    }

    private static File jar(Path directory, Map<String, byte[]> files) throws IOException {
        Path jar = directory.resolve("classes.jar");
        try (OutputStream out = Files.newOutputStream(jar); JarOutputStream entries = new JarOutputStream(out)) {
            for (Map.Entry<String, byte[]> file : files.entrySet()) {
                entries.putNextEntry(new JarEntry(file.getKey()));
                entries.write(file.getValue());
                entries.closeEntry();
            }
        }
        return jar.toFile();
    }
}
