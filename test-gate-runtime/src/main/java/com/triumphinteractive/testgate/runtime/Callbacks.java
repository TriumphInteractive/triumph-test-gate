package com.triumphinteractive.testgate.runtime;

import java.io.IOException;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Finds the callbacks of a project class: the methods through which a library gets a value from the project. A library
 * calls such a method where the static graph has no caller of the project, and may keep what it returns, so that later
 * tests never enter it. {@link Operation} lists the places where known frameworks do that; this is the net for the
 * others. Each call of a callback is a keep window of {@link BootRecorder#CALLBACKS}.
 *
 * <p>A callback returns a value and overrides a method of a library, in its own class or in a subclass of the project:
 * a class that knows nothing of a library still serves it if a subclass adds the type of the library.
 *
 * <p>Not a callback: a method that only a type of the JDK declares, because the JDK keeps a result in an object that the
 * caller holds; a method without a result; a lambda, a method reference, and a closure, which have no type of their own
 * here; a method whose code the Groovy compiler took from a library or wrote for a field; and the contracts of
 * {@link #EACH_TIME} and of the project's own list.
 */
final class Callbacks {

    /**
     * Contracts whose library calls the method each time it needs the result and keeps nothing of it beyond the call,
     * as {@code Type#method}, with {@code *} for all types or all methods. An entry is a claim about the library: without
     * it, an edit of such a method is a full run in a project with a shared context, which is safe. Only this list
     * names all types: an entry of a project names one type.
     */
    static final List<String> EACH_TIME = List.of(
            // The Groovy runtime asks for every call and every property. The compiler writes these methods itself.
            "groovy/lang/GroovyObject#*",
            "*#$getStaticMetaClass",
            // A script and a page run each time. What Grails keeps of a page is its class.
            "groovy/lang/Script#run",
            "org/grails/gsp/GroovyPage#*",
            // Operation.OBJECT observes this call, and Spring says there whether it keeps the object.
            "org/springframework/beans/factory/FactoryBean#getObject",
            // Operation.CONVERTER and Operation.ARGUMENT_RESOLVER observe the choice. The use runs each time.
            "org/springframework/core/convert/converter/Converter#convert",
            "org/springframework/core/convert/converter/GenericConverter#convert",
            "org/springframework/web/method/support/HandlerMethodArgumentResolver#resolveArgument",
            // Spring MVC asks every handler for every call until one says yes.
            "org/springframework/web/method/support/HandlerMethodReturnValueHandler#supportsReturnType",
            // Spring asks the converters for every request and every response, and keeps neither the answer nor what
            // was read. Not the media types of a converter: a resolver keeps them when it is made.
            "org/springframework/http/converter/HttpMessageConverter#canRead",
            "org/springframework/http/converter/HttpMessageConverter#canWrite",
            "org/springframework/http/converter/HttpMessageConverter#read",
            "org/springframework/http/converter/GenericHttpMessageConverter#canRead",
            "org/springframework/http/converter/GenericHttpMessageConverter#canWrite",
            "org/springframework/http/converter/GenericHttpMessageConverter#read",
            "org/springframework/http/converter/SmartHttpMessageConverter#canRead",
            "org/springframework/http/converter/SmartHttpMessageConverter#canWrite",
            "org/springframework/http/converter/SmartHttpMessageConverter#read",
            "org/springframework/http/converter/AbstractHttpMessageConverter#supports",
            "org/springframework/http/converter/AbstractHttpMessageConverter#canRead",
            "org/springframework/http/converter/AbstractHttpMessageConverter#canWrite",
            "org/springframework/http/converter/AbstractHttpMessageConverter#readInternal",
            "org/springframework/http/converter/AbstractHttpMessageConverter#getDefaultContentType",
            "org/springframework/http/converter/AbstractHttpMessageConverter#getContentLength",
            // A JdbcTemplate passes on what these return and keeps nothing.
            "org/springframework/jdbc/core/RowMapper#mapRow",
            "org/springframework/jdbc/core/ResultSetExtractor#extractData",
            "org/springframework/jdbc/core/ConnectionCallback#doInConnection",
            "org/springframework/jdbc/core/StatementCallback#doInStatement",
            "org/springframework/jdbc/core/PreparedStatementCallback#doInPreparedStatement",
            "org/springframework/jdbc/core/CallableStatementCallback#doInCallableStatement",
            "org/springframework/jdbc/core/PreparedStatementCreator#createPreparedStatement",
            "org/springframework/jdbc/core/CallableStatementCreator#createCallableStatement",
            // A TransactionTemplate and a TransactionalOperator return what the callback returned.
            "org/springframework/transaction/support/TransactionCallback#doInTransaction",
            "org/springframework/transaction/reactive/TransactionCallback#doInTransaction",
            // Operation.DESERIALIZER and Operation.DESERIALIZER_2 observe the construction. The use runs each time.
            "com/fasterxml/jackson/databind/JsonDeserializer#deserialize",
            "tools/jackson/databind/ValueDeserializer#deserialize",
            // Operation.CONSTRAINT_VALIDATOR observes the creation. The question runs each time.
            "jakarta/validation/ConstraintValidator#isValid",
            // Operation.ADVICE observes the choice. The advice runs for each call, around all that the method does.
            "org/aopalliance/intercept/MethodInterceptor#invoke",
            // Asked for every exchange. What they return is the exchange that goes on, which nothing keeps.
            "org/springframework/web/server/WebFilter#filter",
            "org/springframework/web/server/WebHandler#handle",
            "org/springframework/web/server/WebExceptionHandler#handle",
            "org/springframework/web/reactive/function/server/HandlerFunction#handle",
            "org/springframework/web/reactive/function/server/HandlerFilterFunction#filter",
            "org/springframework/web/reactive/function/client/ExchangeFilterFunction#filter",
            // Operation.OTHER_ARGUMENT_RESOLVER observes supportsParameter. Resolution runs for each invocation.
            "org/springframework/web/reactive/result/method/HandlerMethodArgumentResolver#resolveArgument",
            "org/springframework/web/reactive/result/method/SyncHandlerMethodArgumentResolver#resolveArgumentValue",
            "org/springframework/messaging/handler/invocation/reactive/HandlerMethodArgumentResolver#resolveArgument",
            "org/springframework/messaging/handler/invocation/reactive/SyncHandlerMethodArgumentResolver#resolveArgumentValue",
            // DispatcherHandler loops over these lists per exchange without caching; WebSocketHandler.handle runs per upgrade.
            "org/springframework/web/reactive/HandlerResultHandler#supports",
            "org/springframework/web/reactive/HandlerResultHandler#handleResult",
            "org/springframework/web/reactive/HandlerAdapter#supports",
            "org/springframework/web/reactive/HandlerAdapter#handle",
            "org/springframework/web/reactive/HandlerMapping#getHandler",
            "org/springframework/web/reactive/DispatchExceptionHandler#handleError",
            "org/springframework/web/reactive/socket/WebSocketHandler#handle",
            // ResponseEntityExceptionHandler dispatches per failed exchange. Not getMessageSource.
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleMethodNotAllowedException",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleNotAcceptableStatusException",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleUnsupportedMediaTypeStatusException",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleMissingRequestValueException",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleUnsatisfiedRequestParameterException",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleWebExchangeBindException",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleHandlerMethodValidationException",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleServerWebInputException",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleResponseStatusException",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleServerErrorException",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleErrorResponseException",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleMethodValidationException",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#handleExceptionInternal",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#createResponseEntity",
            "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler#createProblemDetail",
            // Reactive codecs and readers/writers: reading, writing, decoding, and encoding run per message. Not canRead,
            // canWrite, canDecode, canEncode, or media/mime type getters, which configurers and constructors keep. And
            // not Encoder.encodeValue: an RSocket requester asks it for the data of its setup frame when it connects,
            // once for a connection that later test classes go on using.
            "org/springframework/http/codec/HttpMessageReader#read",
            "org/springframework/http/codec/HttpMessageReader#readMono",
            "org/springframework/http/codec/HttpMessageWriter#write",
            "org/springframework/core/codec/Decoder#decode",
            "org/springframework/core/codec/Decoder#decodeToMono",
            "org/springframework/core/codec/Encoder#encode",
            // Spring Security WebFlux filters ask these per exchange and keep no result.
            "org/springframework/security/web/server/authentication/ServerAuthenticationConverter#convert",
            "org/springframework/security/web/server/authentication/ServerAuthenticationSuccessHandler#onAuthenticationSuccess",
            "org/springframework/security/web/server/authentication/ServerAuthenticationFailureHandler#onAuthenticationFailure",
            "org/springframework/security/web/server/ServerAuthenticationEntryPoint#commence",
            "org/springframework/security/web/server/authorization/ServerAccessDeniedHandler#handle",
            "org/springframework/security/web/server/authentication/logout/ServerLogoutHandler#logout",
            "org/springframework/security/web/server/authentication/logout/ServerLogoutSuccessHandler#onLogoutSuccess",
            "org/springframework/security/web/server/util/matcher/ServerWebExchangeMatcher#matches",
            "org/springframework/security/authorization/ReactiveAuthorizationManager#authorize",
            "org/springframework/security/authorization/ReactiveAuthorizationManager#verify",
            // The authentication managers and filters of Spring Security ask these for every sign-in and for every
            // exchange. What Spring Security keeps of a sign-in is in the session of the client that signed in. Not
            // the servlet UserDetailsService: CachingUserDetailsService keeps its users by name.
            "org/springframework/security/core/userdetails/ReactiveUserDetailsService#findByUsername",
            "org/springframework/security/authentication/ReactiveAuthenticationManager#authenticate",
            "org/springframework/security/web/server/context/ServerSecurityContextRepository#load",
            "org/springframework/security/web/server/context/ServerSecurityContextRepository#save",
            // ReactiveAuditingHandler asks ReactiveAuditorAware on every markCreated/markModified without caching.
            "org/springframework/data/domain/ReactiveAuditorAware#getCurrentAuditor",
            // Asked for every request.
            "org/springframework/web/servlet/HandlerInterceptor#preHandle",
            // The dispatcher asks for each exception, and the filter for each request.
            "org/springframework/web/servlet/HandlerExceptionResolver#resolveException",
            "org/springframework/web/filter/OncePerRequestFilter#shouldNotFilter",
            "grails/artefact/Interceptor#before",
            "grails/artefact/Interceptor#after");

    /** The setting with the contracts that the project adds to {@link #EACH_TIME}, as {@code Type.method} with commas. */
    static final String SETTING = "testgate.perCallCallbacks";
    /** The Gradle DSL option that feeds {@link #SETTING}, named in user-facing uncertainty hints. */
    static final String POLICY_OPTION = "testGate.policy.perCallCallbacks";

    /** The keywords and literals of Java 21. A name segment of an entry cannot be one of them. */
    private static final Set<String> RESERVED = Set.of("abstract", "assert", "boolean", "break", "byte", "case",
            "catch", "char", "class", "const", "continue", "default", "do", "double", "else", "enum", "extends",
            "false", "final", "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
            "interface", "long", "native", "new", "null", "package", "private", "protected", "public", "return",
            "short", "static", "strictfp", "super", "switch", "synchronized", "this", "throw", "throws", "transient",
            "true", "try", "void", "volatile", "while", "_");

    private static final String OBJECT = "java/lang/Object";
    private static final String TRAIT_BRIDGE = "Lorg/codehaus/groovy/transform/trait/Traits$TraitBridge;";
    private static final String GENERATED = "Lgroovy/transform/Generated;";
    /** The accessors of the fields of a Groovy trait. The compiler writes them into each class that has the trait. */
    private static final String TRAIT_FIELDS = "$Trait$FieldHelper";

    /**
     * @param methods  name and descriptor of the methods that a subtype can override, or of those that may be callbacks
     * @param eachTime of the methods that a subtype can override, those whose contract is asked each time
     */
    private record Shape(String superName, List<String> interfaces, Set<String> methods, Set<String> eachTime) {
    }

    /** The shapes that the class files of one loader gave. Loaders are compared by identity: they can define equality. */
    private record Loaded(WeakReference<ClassLoader> loader, Map<String, Optional<Shape>> shapes) {
    }

    private final ProjectClasses project;
    private final Set<String> eachTime;
    private final Consumer<String> uncertain;
    private final List<Loaded> loaded = new ArrayList<>();
    private final Map<String, Boolean> jdk = new ConcurrentHashMap<>();
    /** The classes of the project that a test compiled in another version, with what all these versions have. */
    private final Map<String, Version> versions = new ConcurrentHashMap<>();
    /** The supertypes of each class of the project, and its direct subtypes in the project. Read when first needed. */
    private Map<String, Set<String>> supertypes;
    private Map<String, Set<String>> subtypes;

    Callbacks(ProjectClasses project) {
        this(project, List.of(), reason -> { });
    }

    /** @param ofProject entries like those of {@link #EACH_TIME}, from {@link #entries} */
    Callbacks(ProjectClasses project, Collection<String> ofProject, Consumer<String> uncertain) {
        this.project = project;
        this.eachTime = new HashSet<>(EACH_TIME);
        this.eachTime.addAll(ofProject);
        this.uncertain = uncertain;
    }

    /**
     * Reads the value of {@link #SETTING}: entries with commas between them, each {@code a.b.Type.method} or
     * {@code a.b.Type.*} with the binary name of the type that declares the method. The engine and the Gradle plugin
     * check each entry with the same rule (docs/callback-cases.json), so nothing is trimmed or skipped here: what
     * they refuse makes the recording uncertain.
     * Each part of the type name must be a name: an entry that could mean every type, like {@code *.load}, would
     * take the methods of that name out of every class. Only {@link #EACH_TIME} speaks for all types.
     */
    static List<String> entries(String setting, Consumer<String> uncertain) {
        List<String> result = new ArrayList<>();
        if (setting == null) {
            return result;
        }
        for (String entry : setting.split(",", -1)) {
            if (!isEntry(entry)) {
                uncertain.accept("The entry '" + entry + "' of " + SETTING + " is not of the form Type.method");
                continue;
            }
            int dot = entry.lastIndexOf('.');
            result.add(entry.substring(0, dot).replace('.', '/') + "#" + entry.substring(dot + 1));
        }
        return result;
    }

    /**
     * A type name, a dot, and a method name or {@code *}. Every segment is a Java identifier, read by code points, that
     * is no keyword and no literal of Java 21, and no character of the entry is one that an identifier ignores.
     */
    static boolean isEntry(String entry) {
        int dot = entry.lastIndexOf('.');
        if (dot <= 0 || entry.codePoints().anyMatch(Character::isIdentifierIgnorable)) {
            return false;
        }
        String method = entry.substring(dot + 1);
        if (!method.equals("*") && !isName(method)) {
            return false;
        }
        for (String segment : entry.substring(0, dot).split("\\.", -1)) {
            if (!isName(segment)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isName(String text) {
        if (text.isEmpty() || RESERVED.contains(text) || !Character.isJavaIdentifierStart(text.codePointAt(0))) {
            return false;
        }
        return text.codePoints().allMatch(Character::isJavaIdentifierPart);
    }

    /**
     * Name and descriptor of the callbacks of a class. The class files of its supertypes, and of the supertypes of its
     * subtypes in the project, are read as resources of its loader; no class is loaded. A supertype that cannot be
     * read may declare anything, so every method that could be a callback is one then.
     */
    Set<String> of(byte[] classFile, ClassLoader loader) {
        ClassReader reader = new ClassReader(classFile);
        if (isGeneratedClosure(reader)) {
            return Set.of();
        }
        Set<String> own = candidates(reader);
        if (own.isEmpty()) {
            return Set.of();
        }
        Set<String> inherited = new HashSet<>();
        Walk walk = new Walk(loader, inherited, false);
        walk.visitAll(directSupertypes(reader));
        // A subclass can give a method of this class to a library that this class does not know.
        walk.visitAll(subtypesOf(reader.getClassName()));
        if (walk.unreadable) {
            return own;
        }
        Set<String> result = new TreeSet<>(own);
        result.retainAll(inherited);
        return result;
    }

    /** Whether a supertype of the class is one of which a test compiled another version, however far up. */
    boolean extendsVersion(byte[] classFile, ClassLoader loader) {
        if (versions.isEmpty()) {
            return false;
        }
        Walk walk = new Walk(loader, new HashSet<>(), true);
        walk.visitAll(directSupertypes(new ClassReader(classFile)));
        return !Collections.disjoint(walk.ofProject, versions.keySet());
    }

    /**
     * The callbacks of another version of a class of the project, also those that it inherits: no class file says that
     * this version gives them to a library. A class is defined after its supertypes, so their versions are known.
     */
    Set<String> ofVersion(byte[] classFile, ClassLoader loader) throws IOException {
        ClassReader reader = new ClassReader(classFile);
        if (isGeneratedClosure(reader)) {
            return Set.of();
        }
        Set<String> methods = candidates(reader);
        versions.merge(reader.getClassName(), new Version(directSupertypes(reader), Set.copyOf(methods)),
                Version::with);
        Set<String> inherited = new HashSet<>();
        Walk walk = new Walk(loader, inherited, true);
        walk.visitAll(directSupertypes(reader));
        for (String type : walk.ofProject) {
            Version version = versions.get(type);
            if (version != null) {
                methods.addAll(version.methods);
            }
            for (Path file : project.files(type)) {
                byte[] bytes = Files.readAllBytes(file);
                Set<String> unseen = candidates(new ClassReader(bytes));
                unseen.removeAll(of(bytes, loader));
                methods.addAll(unseen);
            }
        }
        walk.visitAll(subtypesOf(reader.getClassName()));
        if (!walk.unreadable) {
            methods.retainAll(inherited);
        }
        return methods;
    }

    private static Set<String> directSupertypes(ClassReader reader) {
        Set<String> types = new TreeSet<>(List.of(reader.getInterfaces()));
        if (reader.getSuperName() != null) {
            types.add(reader.getSuperName());
        }
        return types;
    }

    private record Version(Set<String> supertypes, Set<String> methods) {

        private Version with(Version other) {
            return new Version(union(supertypes, other.supertypes), union(methods, other.methods));
        }

        private static Set<String> union(Set<String> one, Set<String> other) {
            Set<String> all = new TreeSet<>(one);
            all.addAll(other);
            return all;
        }
    }

    /**
     * Whether the Groovy compiler wrote the class for a closure. In statically compiled code such a class has methods
     * named {@code call}, which override those of {@code Closure}. They only pass the call on, and a closure is often
     * around a whole request or a whole test. A subclass of {@code Closure} that is written by hand has no such mark.
     */
    private static boolean isGeneratedClosure(ClassReader reader) {
        return "groovy/lang/Closure".equals(reader.getSuperName())
                && List.of(reader.getInterfaces()).contains("org/codehaus/groovy/runtime/GeneratedClosure");
    }

    private final class Walk {

        private final ClassLoader loader;
        private final Set<String> inherited;
        /** The methods that a type and its supertypes declare as asked each time, for each type that was visited. */
        private final Map<String, Set<String>> visited = new HashMap<>();
        private final Set<String> ofProject = new HashSet<>();
        private final boolean withVersions;
        private boolean unreadable;

        /** @param withVersions a class of the project also has the supertypes of its other versions */
        private Walk(ClassLoader loader, Set<String> inherited, boolean withVersions) {
            this.loader = loader;
            this.inherited = inherited;
            this.withVersions = withVersions;
        }

        private void visitAll(Set<String> types) {
            types.forEach(type -> visit(type, false));
        }

        /**
         * @param throughLibrary a library type has this supertype, so the library can call through it
         * @return the methods that this type of a library and its supertypes declare as asked each time. A type that
         *         declares such a method again is asked through the same contract, so its method is no callback either.
         */
        private Set<String> visit(String name, boolean throughLibrary) {
            if (name == null || name.equals(OBJECT)) {
                return Set.of();
            }
            Set<String> known = visited.get(name + throughLibrary);
            if (known != null) {
                return known;
            }
            Set<String> eachTime = new HashSet<>();
            visited.put(name + throughLibrary, eachTime);
            boolean ofJdk = jdk.computeIfAbsent(name, Callbacks::isOfJdk);
            if (ofJdk && !throughLibrary) {
                return eachTime;
            }
            Version version = withVersions ? versions.get(name) : null;
            if (version != null || !ofJdk && !project.files(name).isEmpty()) {
                hierarchy();
                ofProject.add(name);
                visitAll(supertypes.getOrDefault(name, Set.of()));
                if (version != null) {
                    visitAll(version.supertypes);
                }
                return eachTime;
            }
            Shape shape = read(name, ofJdk).orElse(null);
            if (shape == null) {
                unreadable = true;
                return eachTime;
            }
            eachTime.addAll(shape.eachTime);
            eachTime.addAll(visit(shape.superName, true));
            shape.interfaces.forEach(type -> eachTime.addAll(visit(type, true)));
            if (!name.endsWith(TRAIT_FIELDS)) {
                shape.methods.stream().filter(method -> !eachTime.contains(method)).forEach(inherited::add);
            }
            return eachTime;
        }

        private Optional<Shape> read(String name, boolean ofJdk) {
            return shapesOf(loader).computeIfAbsent(name, key -> {
                try {
                    byte[] bytes = resource(ofJdk ? ClassLoader.getPlatformClassLoader() : loader, name);
                    return Optional.ofNullable(bytes == null ? null : overridable(bytes, name));
                } catch (IOException | RuntimeException e) {
                    return Optional.empty();
                }
            });
        }
    }

    private synchronized Map<String, Optional<Shape>> shapesOf(ClassLoader loader) {
        loaded.removeIf(known -> known.loader.get() == null);
        for (Loaded known : loaded) {
            if (known.loader.get() == loader) {
                return known.shapes;
            }
        }
        Map<String, Optional<Shape>> shapes = new ConcurrentHashMap<>();
        loaded.add(new Loaded(new WeakReference<>(loader), shapes));
        return shapes;
    }

    /** All subtypes of a class in the project, however far. */
    private Set<String> subtypesOf(String className) {
        hierarchy();
        Set<String> result = new TreeSet<>();
        Deque<String> open = new ArrayDeque<>(subtypes.getOrDefault(className, Set.of()));
        while (!open.isEmpty()) {
            String subtype = open.pop();
            if (result.add(subtype)) {
                open.addAll(subtypes.getOrDefault(subtype, Set.of()));
            }
        }
        return result;
    }

    /** Needs the supertypes of every class of the project, once. */
    private synchronized void hierarchy() {
        if (supertypes != null) {
            return;
        }
        List<String> problems = new ArrayList<>();
        Map<String, Set<String>> up = project.supertypes(() -> readSupertypes(problems), problems::isEmpty);
        problems.forEach(uncertain);
        Map<String, Set<String>> down = new HashMap<>();
        up.forEach((name, types) -> types.stream().filter(type -> !project.files(type).isEmpty())
                .forEach(type -> down.computeIfAbsent(type, key -> new TreeSet<>()).add(name)));
        subtypes = down;
        supertypes = up;
    }

    /**
     * Reads every class file of the project. One that cannot be read may give any method of its supertypes to a
     * library, and nothing can tell which.
     */
    private Map<String, Set<String>> readSupertypes(List<String> problems) {
        Map<String, Set<String>> up = new HashMap<>();
        for (String name : project.names()) {
            for (Path file : project.files(name)) {
                try {
                    ClassReader reader = new ClassReader(Files.readAllBytes(file));
                    Set<String> types = up.computeIfAbsent(name, key -> new TreeSet<>());
                    if (reader.getSuperName() != null) {
                        types.add(reader.getSuperName());
                    }
                    types.addAll(List.of(reader.getInterfaces()));
                } catch (IOException | RuntimeException e) {
                    problems.add("The supertypes of the class file " + file + " could not be read: "
                            + Failures.text(e));
                }
            }
        }
        return up;
    }

    private static boolean isOfJdk(String name) {
        return ClassLoader.getPlatformClassLoader().getResource(name + ".class") != null;
    }

    private static byte[] resource(ClassLoader loader, String name) throws IOException {
        try (InputStream in = loader.getResourceAsStream(name + ".class")) {
            return in == null ? null : in.readAllBytes();
        }
    }

    /** The methods of a type of a library that a subtype can override, without the contracts that are asked each time. */
    private Shape overridable(byte[] classFile, String name) {
        ClassReader reader = new ClassReader(classFile);
        Set<String> methods = new TreeSet<>();
        Set<String> eachTime = new TreeSet<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String descriptor, String signature,
                    String[] exceptions) {
                int never = Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL;
                if ((access & never) == 0 && returnsValue(method, descriptor)) {
                    (isEachTime(name, method) ? eachTime : methods).add(method + descriptor);
                }
                return null;
            }
        }, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return new Shape(reader.getSuperName(), List.of(reader.getInterfaces()), methods, eachTime);
    }

    /**
     * The methods of a class of the project that can be callbacks. Three kinds of methods that the Groovy compiler
     * writes have no code of the project and are none: the bridge to a method of a trait of a library, whose code is in
     * the library; the method that only passes a call on to such a bridge, with an erased result; and the getter that
     * only reads a field of the object.
     */
    private Set<String> candidates(ClassReader reader) {
        String className = reader.getClassName();
        Set<String> methods = new TreeSet<>();
        Set<String> ofLibraryTraits = new HashSet<>();
        Map<String, String> bridges = new HashMap<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                    String[] exceptions) {
                int never = Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE;
                if ((access & never) != 0 || !returnsValue(name, descriptor)) {
                    return null;
                }
                String method = name + descriptor;
                String call = name + descriptor.substring(0, descriptor.indexOf(')') + 1);
                methods.add(method);
                if ((access & Opcodes.ACC_BRIDGE) != 0) {
                    bridges.put(method, call);
                }
                return new FieldRead(className) {
                    private boolean generated;

                    @Override
                    public AnnotationVisitor visitAnnotation(String annotation, boolean visible) {
                        generated |= annotation.equals(GENERATED);
                        return !annotation.equals(TRAIT_BRIDGE) ? null : new AnnotationVisitor(Opcodes.ASM9) {
                            @Override
                            public void visit(String member, Object value) {
                                // The code of a trait of the project is code of the project: its bridge stays.
                                if (member.equals("traitClass") && value instanceof Type trait
                                        && project.files(trait.getInternalName()).isEmpty()) {
                                    methods.remove(method);
                                    ofLibraryTraits.add(call);
                                }
                            }
                        };
                    }

                    @Override
                    public void visitEnd() {
                        if (generated && onlyReadsField()) {
                            methods.remove(method);
                        }
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        bridges.forEach((method, call) -> {
            if (ofLibraryTraits.contains(call)) {
                methods.remove(method);
            }
        });
        return methods;
    }

    private static boolean returnsValue(String name, String descriptor) {
        return !name.startsWith("<") && !descriptor.endsWith(")V");
    }

    /** Whether the code of a method is nothing but: load this, read a field of this class, return it. */
    private static class FieldRead extends MethodVisitor {

        private final String className;
        private int step;

        FieldRead(String className) {
            super(Opcodes.ASM9);
            this.className = className;
        }

        boolean onlyReadsField() {
            return step == 3;
        }

        @Override
        public void visitVarInsn(int opcode, int variable) {
            step = step == 0 && opcode == Opcodes.ALOAD && variable == 0 ? 1 : -1;
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            step = step == 1 && opcode == Opcodes.GETFIELD && owner.equals(className) ? 2 : -1;
        }

        @Override
        public void visitInsn(int opcode) {
            if (opcode != Opcodes.NOP) {
                step = step == 2 && opcode >= Opcodes.IRETURN && opcode <= Opcodes.ARETURN ? 3 : -1;
            }
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            step = -1;
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            step = -1;
        }

        @Override
        public void visitMethodInsn(int opcode, String owner, String name, String descriptor, boolean isInterface) {
            step = -1;
        }

        @Override
        public void visitInvokeDynamicInsn(String name, String descriptor, Handle bootstrap, Object... arguments) {
            step = -1;
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            step = -1;
        }

        @Override
        public void visitLdcInsn(Object value) {
            step = -1;
        }

        @Override
        public void visitIincInsn(int variable, int increment) {
            step = -1;
        }

        @Override
        public void visitTableSwitchInsn(int min, int max, Label otherwise, Label... labels) {
            step = -1;
        }

        @Override
        public void visitLookupSwitchInsn(Label otherwise, int[] keys, Label[] labels) {
            step = -1;
        }

        @Override
        public void visitMultiANewArrayInsn(String descriptor, int dimensions) {
            step = -1;
        }
    }

    boolean isEachTime(String type, String method) {
        return eachTime.contains(type + "#" + method) || eachTime.contains(type + "#*")
                || eachTime.contains("*#" + method);
    }
}
