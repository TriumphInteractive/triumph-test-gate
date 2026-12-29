package com.triumphinteractive.testgate.runtime;

import java.util.ArrayList;
import java.util.List;

/**
 * The table of observed operations: the methods of frameworks that get calls to {@link ContextLoads}. The transformer
 * and the checks that an operation could be observed both read it, so they cannot differ.
 *
 * <p>A row names the class that declares the method, or none: then every class with such a method counts, also one of
 * another library or of the project. In a method name and a descriptor, {@code *} stands for any text.
 *
 * <p>A window that puts what runs into the boot set tells what the method returns, where that is an object: the value of
 * a future is made after the method has returned. The windows of a boot, of a context that pauses, and of a method
 * that returns nothing or a description have no such result, and the cache aspect as a whole returns what the cached
 * method returned or what the cache had.
 */
enum Operation {

    /**
     * Spring TestContext: a delegate gets a context, from its cache or by loading it. The delegate of Spring asks a
     * context cache first, and what the cache answers says whether the load is a hit. A method without that question
     * says nothing, so each of its loads counts as a boot.
     */
    LOAD(null, "loadContext", "(Lorg/springframework/test/context/MergedContextConfiguration;)"
            + "Lorg/springframework/context/ApplicationContext;", true, Check.DELEGATE,
            new Entry("loadStarted", 2, null, true), new Entry("loadFinished", Entry.RESULT),
            new Inside("org/springframework/test/context/cache/ContextCache", "get",
                    "(Lorg/springframework/test/context/MergedContextConfiguration;)"
                            + "Lorg/springframework/context/ApplicationContext;", false, false, "cacheAnswered",
                    "(Ljava/lang/Object;)V")),
    /** A context that the cache has paused starts again, or pauses. Counts inside of a cache hit. */
    SWITCH(null, "restart|pause", "()V", false, Check.CONTEXT,
            new Entry("switchStarted", 0), new Entry("switchFinished", 0)),
    /** A bean factory creates a singleton, or waits for the thread that does. */
    SINGLETON(null, "getSingleton", "(Ljava/lang/String;Lorg/springframework/beans/factory/ObjectFactory;)"
            + "Ljava/lang/Object;", true, Check.BEAN_FACTORY, new Entry("singletonStarted", 2),
            new Entry("keepFinished", Entry.RESULT)),
    /** A bean factory asks a factory bean for its object. Its parameters vary between the versions. */
    OBJECT(null, "getObjectFromFactoryBean", "(Lorg/springframework/beans/factory/FactoryBean;*)Ljava/lang/Object;",
            true, Check.BEAN_FACTORY, new Entry("objectStarted", 1), new Entry("keepFinished", Entry.RESULT),
            new Inside(null, "containsSingleton", "(Ljava/lang/String;)Z", false, false, "objectKept", "(Z)V"),
            new Inside("org/springframework/beans/factory/FactoryBean", "isSingleton", "()Z", false, false,
                    "objectKept", "(Z)V")),
    /** A bean factory finds out what the object of a factory bean is, for one that exists and for one that it must create. */
    OBJECT_TYPE(null, "getTypeForFactoryBean", "*Lorg/springframework/*", true, Check.BEAN_FACTORY,
            new Entry("keepStarted", 1), new Entry("keepFinished", 0)),
    /** A bean factory asks a factory bean how long its object lives, and remembers which beans of a type are singletons. */
    QUESTION(null, "isSingleton|isPrototype", "(Ljava/lang/String;)Z", false, Check.BEAN_FACTORY,
            new Entry("keepStartedIf", 1, "org.springframework.beans.factory.BeanFactory"),
            new Entry("keepFinished", 0)),
    /**
     * A bean factory gets a bean of another scope than singleton and prototype. The window opens at the call of the
     * scope and lasts until the method ends; the bean factory is the container. The scope of a request ends with the
     * request and gets no window.
     */
    SCOPED_BEAN(null, "doGetBean", "(Ljava/lang/String;Ljava/lang/Class;[Ljava/lang/Object;Z)Ljava/lang/Object;", true,
            Check.BEAN_FACTORY, new Entry("pendingStarted", 1), new Entry("keepFinished", Entry.RESULT),
            new Inside("org/springframework/beans/factory/config/Scope", "get",
                    "(Ljava/lang/String;Lorg/springframework/beans/factory/ObjectFactory;)Ljava/lang/Object;", true,
                    true, "scopeAsked", "(Ljava/lang/Object;)V")),
    /**
     * A bean factory makes an object of a class for a caller, which keeps it for as long as it likes: a validator, a
     * converter of the JPA, a job.
     */
    CREATED(null, "createBean|autowire", "(Ljava/lang/Class;*)Ljava/lang/Object;", false, Check.BEAN_FACTORY,
            new Entry("keepStartedIf", 1, "org.springframework.beans.factory.BeanFactory"),
            new Entry("keepFinished", Entry.RESULT)),
    /**
     * A bean factory shows the definition of a bean to its post processors, once, when it first creates the bean. What
     * they do to the definition stays, also for a bean that is made for every caller.
     */
    MERGED_DEFINITION("org/springframework/beans/factory/support/AbstractAutowireCapableBeanFactory",
            "applyMergedBeanDefinitionPostProcessors",
            "(Lorg/springframework/beans/factory/support/RootBeanDefinition;Ljava/lang/Class;Ljava/lang/String;)V", true,
            Check.OWNER, new Entry("keepStarted", 1), new Entry("keepFinished", 0)),
    /** A context sets up what it keeps. */
    REFRESH(null, "refresh", "()V", false, Check.NONE,
            new Entry("keepStartedIf", 1, "org.springframework.context.ConfigurableApplicationContext"),
            new Entry("keepFinished", 0)),
    /** A Spring Boot application starts. Its context says when it ends. */
    RUN(null, "run", "([Ljava/lang/String;)Lorg/springframework/context/ConfigurableApplicationContext;", true,
            Check.NONE, new Entry("keepStarted", 1), new Entry("runFinished", Entry.RESULT)),
    /** A bean factory or a context ends. */
    DESTROY(null, "destroySingletons|destroyBeans", "()V", false, Check.NONE, null, new Entry("destroyed", Entry.THIS)),
    /** A test gets its delegate. */
    MANAGER("org/springframework/test/context/TestContextManager", "<init>", "*", true, Check.OWNER, null,
            new Entry("managerCreated", Entry.THIS)),

    /**
     * Spring MVC remembers which resolver supports a parameter. The window opens when it asks the first resolver, so a
     * parameter that it knows costs nothing.
     */
    ARGUMENT_RESOLVER("org/springframework/web/method/support/HandlerMethodArgumentResolverComposite",
            "getArgumentResolver", "(Lorg/springframework/core/MethodParameter;)*", true, Check.OWNER,
            new Entry("choicePending", 0), new Entry("keepFinished", Entry.RESULT),
            new Inside(null, "supportsParameter", "(Lorg/springframework/core/MethodParameter;)Z", true, true,
                    "choiceMade", "()V")),
    /** The same in the other modules of Spring that have such a class, for example for messages. */
    OTHER_ARGUMENT_RESOLVER(null, "getArgumentResolver", "(Lorg/springframework/core/MethodParameter;)*", true,
            Check.NONE, new Entry("choicePending", 0), new Entry("keepFinished", Entry.RESULT),
            new Inside(null, "supportsParameter", "(Lorg/springframework/core/MethodParameter;)Z", true, true,
                    "choiceMade", "()V")),
    /** A conversion service remembers which converter converts one type to another. Runs only when it does not know. */
    CONVERTER("org/springframework/core/convert/support/GenericConversionService$Converters", "find",
            "(Lorg/springframework/core/convert/TypeDescriptor;Lorg/springframework/core/convert/TypeDescriptor;)*", true,
            Check.OWNER, new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    /**
     * A conversion service asks the factory of a field annotation for a printer or a parser, inside of a conversion,
     * and keeps it for the annotation and the type. The window opens at that question.
     */
    FORMAT_PRINTER("org/springframework/format/support/FormattingConversionService$AnnotationPrinterConverter",
            "convert", "(Ljava/lang/Object;Lorg/springframework/core/convert/TypeDescriptor;"
                    + "Lorg/springframework/core/convert/TypeDescriptor;)Ljava/lang/Object;", true, Check.OWNER,
            new Entry("choicePending", 0), new Entry("keepFinished", Entry.RESULT),
            new Inside("org/springframework/format/AnnotationFormatterFactory", "getPrinter",
                    "(Ljava/lang/annotation/Annotation;Ljava/lang/Class;)Lorg/springframework/format/Printer;", true,
                    true, "choiceMade", "()V")),
    FORMAT_PARSER("org/springframework/format/support/FormattingConversionService$AnnotationParserConverter",
            "convert", "(Ljava/lang/Object;Lorg/springframework/core/convert/TypeDescriptor;"
                    + "Lorg/springframework/core/convert/TypeDescriptor;)Ljava/lang/Object;", true, Check.OWNER,
            new Entry("choicePending", 0), new Entry("keepFinished", Entry.RESULT),
            new Inside("org/springframework/format/AnnotationFormatterFactory", "getParser",
                    "(Ljava/lang/annotation/Annotation;Ljava/lang/Class;)Lorg/springframework/format/Parser;", true,
                    true, "choiceMade", "()V")),
    /** An event multicaster remembers which listeners get an event of a type. Runs only when it does not know. */
    LISTENERS("org/springframework/context/event/AbstractApplicationEventMulticaster", "retrieveApplicationListeners",
            "(Lorg/springframework/core/ResolvableType;*)Ljava/util/Collection;", true, Check.OWNER,
            new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    /** A proxy of Spring AOP remembers which advice applies to a method. Runs only when it does not know. */
    ADVICE("org/springframework/aop/framework/DefaultAdvisorChainFactory", "getInterceptorsAndDynamicInterceptionAdvice",
            "(Lorg/springframework/aop/framework/Advised;Ljava/lang/reflect/Method;Ljava/lang/Class;)Ljava/util/List;",
            true, Check.OWNER, new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    /**
     * The cache aspect of Spring handles a call. Once it has the operations of the method, and they are more than
     * evictions, all that follows decides what a cache gets: the conditions and the keys of the annotations, the caches
     * that a resolver names, the method, the veto, and the write.
     */
    CACHE("org/springframework/cache/interceptor/CacheAspectSupport", "execute",
            "(Lorg/springframework/cache/interceptor/CacheOperationInvoker;Ljava/lang/Object;Ljava/lang/reflect/Method;"
                    + "[Ljava/lang/Object;)Ljava/lang/Object;", true, Check.OWNER,
            Entry.ofLocal("cacheStarted", 3), new Entry("keepFinished", 0),
            new Inside("org/springframework/cache/interceptor/CacheOperationSource", "getCacheOperations",
                    "(Ljava/lang/reflect/Method;Ljava/lang/Class;)Ljava/util/Collection;", false, true,
                    "cacheOperations", "(Ljava/lang/Object;)V")),
    /**
     * The cache aspect runs the method: there was no entry, or the method always runs. A result that is a future gets its
     * value later.
     */
    CACHED_METHOD("org/springframework/cache/interceptor/CacheAspectSupport", "invokeOperation",
            "(Lorg/springframework/cache/interceptor/CacheOperationInvoker;)Ljava/lang/Object;", true, Check.OWNER,
            new Entry("cachePartStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    /**
     * The cache aspect goes on after the lookup: it runs the method, asks the conditions of the puts, and writes. For a
     * future from the cache, it does so when the future is complete, on whatever thread.
     */
    CACHE_EVALUATION("org/springframework/cache/interceptor/CacheAspectSupport", "evaluate",
            "(Ljava/lang/Object;Lorg/springframework/cache/interceptor/CacheOperationInvoker;Ljava/lang/reflect/Method;"
                    + "Lorg/springframework/cache/interceptor/CacheAspectSupport$CacheOperationContexts;)"
                    + "Ljava/lang/Object;", true, Check.OWNER,
            Entry.ofLocal("cacheEvaluationStarted", 3), new Entry("keepFinished", 0)),
    /** The cache aspect writes an entry: it asks the veto and, for the result, the key. Also after a future is complete. */
    CACHE_PUT("org/springframework/cache/interceptor/CacheAspectSupport$CachePutRequest", "performCachePut",
            "(Ljava/lang/Object;)V", true, Check.OWNER, new Entry("keptStarted", 0), new Entry("keepFinished", 0)),
    /** The cache aspect evicts: it asks the condition and the key of each eviction. What stays is what it keeps. */
    CACHE_EVICTION("org/springframework/cache/interceptor/CacheAspectSupport", "performCacheEvicts",
            "(Ljava/util/List;Ljava/lang/Object;)V", true, Check.OWNER,
            new Entry("keptStarted", 0), new Entry("keepFinished", 0)),
    /** The cache aspect for the annotations of JCache gets a result, from the cache or from the method. */
    JCACHE_RESULT("org/springframework/cache/jcache/interceptor/CacheResultInterceptor", "invoke",
            "(Lorg/springframework/cache/interceptor/CacheOperationInvocationContext;"
                    + "Lorg/springframework/cache/interceptor/CacheOperationInvoker;)Ljava/lang/Object;", true,
            Check.OWNER, new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    /** A servlet container initializes a servlet or a filter, at its start or at the first request. */
    SERVLET(null, "init", "(Ljakarta/servlet/ServletConfig;)V", true, Check.NONE, new Entry("keptStarted", 0),
            new Entry("keepFinished", 0)),
    FILTER(null, "init", "(Ljakarta/servlet/FilterConfig;)V", true, Check.NONE, new Entry("keptStarted", 0),
            new Entry("keepFinished", 0)),
    /** Hibernate Validator creates the validator of a constraint, initializes it, and keeps it. */
    CONSTRAINT_VALIDATOR(
            "org/hibernate/validator/internal/engine/constraintvalidation/AbstractConstraintValidatorManagerImpl",
            "createAndInitializeValidator", "*Ljakarta/validation/ConstraintValidator;", true, Check.OWNER,
            new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    /**
     * Jackson 3 and 2 build the serializer or the deserializer of a type and keep it. After that, they ask the one that
     * they have which one to use for a property or for a root value, and they make the resolver of the type ids of a
     * base type. The object that asked keeps these answers.
     */
    SERIALIZER("tools/jackson/databind/SerializationContext",
            "_createAndCache*|handle*Contextualization|findTypeSerializer|findPropertyTypeSerializer", "*", true,
            Check.OWNER, new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    DESERIALIZER("tools/jackson/databind/deser/DeserializerCache", "_createAndCache*", "*", true, Check.OWNER,
            new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    DESERIALIZER_CONTEXT("tools/jackson/databind/DeserializationContext",
            "handle*Contextualization|findTypeDeserializer|findPropertyTypeDeserializer"
                    + "|findPropertyContentTypeDeserializer", "*", true, Check.OWNER,
            new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    SERIALIZER_2("com/fasterxml/jackson/databind/SerializerProvider",
            "_createAndCache*|handle*Contextualization|findTypeSerializer", "*", true, Check.OWNER,
            new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    DESERIALIZER_2("com/fasterxml/jackson/databind/deser/DeserializerCache", "_createAndCache*", "*", true, Check.OWNER,
            new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    DESERIALIZER_CONTEXT_2("com/fasterxml/jackson/databind/DeserializationContext", "handle*Contextualization", "*",
            true, Check.OWNER, new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    DESERIALIZER_TYPE_2("com/fasterxml/jackson/databind/deser/BasicDeserializerFactory", "findTypeDeserializer", "*",
            true, Check.OWNER, new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    /** Grails remembers which URL mapping matches an address. Runs only when it does not know. */
    URL_MAPPING("org/grails/web/mapping/DefaultUrlMappingsHolder", "matchMapping",
            "(Lgrails/web/mapping/UrlMapping;*)Lgrails/web/mapping/UrlMappingInfo;", true, Check.OWNER,
            new Entry("keptStarted", 0), new Entry("keepFinished", Entry.RESULT)),
    /**
     * Tomcat handles a request, with all filters. No window: what the thread runs is no part of a window that another
     * thread has open, unless that one may wait for it.
     */
    REQUEST("org/apache/catalina/connector/CoyoteAdapter", "service",
            "(Lorg/apache/coyote/Request;Lorg/apache/coyote/Response;)V", false, Check.NONE,
            new Entry("workStarted", 0), new Entry("workFinished", 0)),
    /** The same for a method that Spring calls by the clock. */
    SCHEDULED("org/springframework/scheduling/support/ScheduledMethodRunnable", "run", "()V", false, Check.NONE,
            new Entry("workStarted", 0), new Entry("workFinished", 0));

    /** Which check needs the operation. */
    enum Check {
        NONE,
        /** The class that declares the method of the delegate of a test must have it. */
        DELEGATE,
        /** The class that declares the method of a context of the TestContext framework must have it. */
        CONTEXT,
        /** Every class of the bean factory of such a context that declares such a method must have it, and one must. */
        BEAN_FACTORY,
        /** The class of the row must have it when it is loaded. */
        OWNER
    }

    /**
     * A call to {@link ContextLoads}. After the arguments that are named here, each call gets the row and the method
     * that it comes from as a text, for the messages.
     *
     * @param arguments how many local variables it gets, or {@link #RESULT} for what the method returns (null if it
     *                  throws or returns no object), or {@link #THIS}, only when the method returns
     * @param from      the first of these local variables; 0 is {@code this}
     * @param type      a next argument: the name of the type that the object must have for the window to count, or
     *                  null
     * @param asksInside a next argument: whether the method has every call of the row that it is told of inside
     */
    record Entry(String name, int arguments, int from, String type, boolean asksInside) {

        static final int RESULT = -1;
        static final int THIS = -2;

        Entry(String name, int arguments) {
            this(name, arguments, 0, null, false);
        }

        Entry(String name, int arguments, String type) {
            this(name, arguments, 0, type, false);
        }

        Entry(String name, int arguments, String type, boolean asksInside) {
            this(name, arguments, 0, type, asksInside);
        }

        /** A call that gets one local variable. */
        static Entry ofLocal(String name, int local) {
            return new Entry(name, 1, local, null, false);
        }

        String descriptor() {
            int objects = arguments == RESULT || arguments == THIS ? 1 : arguments;
            return "(" + "Ljava/lang/Object;".repeat(objects) + (type == null ? "" : "Ljava/lang/String;")
                    + (asksInside ? "Z" : "") + "Ljava/lang/String;)V";
        }
    }

    /**
     * A call inside of the method that the recorder is told of.
     *
     * @param owner           the class of the called method, or null for any
     * @param before          before the call, with the object that is called if the entry takes one; otherwise after
     *                        it, with its result
     * @param required        a method without this call is not the operation. False only where the recorder then
     *                        takes the safe side by itself: a load without an answer of the cache is a boot, and an
     *                        object of a factory bean without an answer is kept
     * @param entry           the method of {@link ContextLoads}
     * @param entryDescriptor its descriptor
     */
    record Inside(String owner, String name, String descriptor, boolean before, boolean required, String entry,
            String entryDescriptor) {

        boolean matches(String calledOwner, String calledName, String calledDescriptor) {
            return calledName.equals(name) && calledDescriptor.equals(descriptor)
                    && (owner == null || owner.equals(calledOwner));
        }
    }

    final String owner;
    final String method;
    final String descriptor;
    /** The signature alone says that this is the operation, so a class that cannot call the recorder is a problem. */
    final boolean certain;
    final Check check;
    /** Null if nothing is called at the start. */
    final Entry start;
    final Entry finish;
    final List<Inside> inside;

    Operation(String owner, String method, String descriptor, boolean certain, Check check, Entry start, Entry finish,
            Inside... inside) {
        this.owner = owner;
        this.method = method;
        this.descriptor = descriptor;
        this.certain = certain;
        this.check = check;
        this.start = start;
        this.finish = finish;
        this.inside = List.of(inside);
    }

    /** Whether a method with this name and descriptor, declared by this class, is the operation. */
    boolean matches(String className, String name, String methodDescriptor) {
        return (owner == null || owner.equals(className)) && names().stream().anyMatch(pattern -> like(pattern, name))
                && like(descriptor, methodDescriptor);
    }

    /**
     * The method names of the row. A row with a class needs a method for each of them. A row without a class finds
     * any of them in any class, and a class may have only some.
     */
    List<String> names() {
        return List.of(method.split("\\|"));
    }

    /**
     * What the constant pool of a class with the operation must have: a class that declares a method has its name and
     * its descriptor as constants. A name that many other classes have says too little, and a pattern is no constant.
     */
    List<String> constants() {
        if (owner != null) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (String name : names()) {
            boolean common = name.equals("run") || name.equals("init");
            result.add(common ? descriptor : name);
        }
        return result;
    }

    /** Matches a text with a pattern in which {@code *} stands for any text. */
    static boolean like(String pattern, String text) {
        int star = pattern.indexOf('*');
        if (star < 0) {
            return pattern.equals(text);
        }
        String head = pattern.substring(0, star);
        if (!text.startsWith(head)) {
            return false;
        }
        String rest = pattern.substring(star + 1);
        for (int from = head.length(); from <= text.length(); from++) {
            if (like(rest, text.substring(from))) {
                return true;
            }
        }
        return false;
    }
}
