# Module contracts and design decisions

This file refines `ARCHITECTURE.md`. Where the two differ, this file wins; each difference is marked **Changed**.
Java types in `test-gate-core` (`core.graph`, `core.coverage`, `core.selection`, `core.policy`, `core.verify`) are the
other half of the contract.

## 1. Targets (**Changed**)

One release line supports both lanes. Published modules compile for Java 21 and against the lower lane.

| Lane | Grails | Spring Boot | Groovy | Spock | JUnit |
|---|---|---|---|---|---|
| `grails8` | 8.0.2, 8.1.1 | 4.1.3 (Boot-only: 4.1.4) | 5.1.4 | 2.4-groovy-5.0 | 6.0.3 |
| `grails9` | 9.0.0-M1 | 4.2.0 (Boot-only: 4.2.1) | 6.0.1 | 2.5-groovy-6.0 | 6.1.3 |

Grails 7 and Spring Boot 3.x are out of scope. Gradle 9.x, Java 21 and 25.

## 2. Processes and class paths

Three separate worlds:

1. **Gradle plugin** (`test-gate-gradle-plugin`): no dependency on any other module. Resolves the others by coordinates
   into `testGateTools` and `testGateRuntime`.
2. **Engine process** (`testGateTools` = core + enabled adapters + libraries): started with `ExecOperations.javaexec`,
   main class `com.triumphinteractive.testgate.core.cli.Main`. This keeps our Groovy parser away from Gradle's Groovy
   and from the user's Groovy, and keeps task actions free of `Project`.
3. **Test JVM** (`testGateRuntime` = `test-gate-runtime` only, **Changed**): appended to the class path of `Test` tasks and
   attached as their agent, only while recording. It must bring in no third-party library. Neither core nor an adapter is
   ever here.

Adapter jars serve world 2 only. They declare core and its libraries as `compileOnly`.

## 3. Edge direction

`Edge(source, target)` means **source depends on target**. Impact walks backwards from changed targets. Example:
`file:orders/show.gsp -> file:orders/_row.gsp`, `route:controller-views/orders -> file:orders/show.gsp`,
`class:gsp_orders_show -> file:orders/show.gsp`, `test:a.b.OrderSpec -> class:a/b/OrderSpec`.

Controllers never get an edge to their views. They would drag boot classes into every view edit. Tests reach a view
through dynamic coverage of the controller and an explicit link: a test whose coverage contains controller `X`
depends on `route:controller-views/X`. Contributors express this as the edge
`route:controller-views/orders -> class:<controller>` of kind `route-owner`. The selector treats `route-owner` edges in a
special way: they are ignored in the backwards walk, but if the walk reaches a `route:controller-views/*` node, the tests
that depend on its owner class (dynamically or statically) are selected **without** applying the boot check to the owner,
unless the owner did more at boot than being created (section 6).

## 4. Static graph

- Typed references only (ASM). Never join Groovy call names with class members.
- `dispatch:<T>`: if class `A` uses project type `T` (owner of a call, field type, parameter, and so on, but not merely as
  its own supertype), add `A -> class:T` and `A -> dispatch:T`; add `dispatch:T -> class:S` for each direct project
  subtype `S`, and `dispatch:T -> dispatch:S`. A change in an implementation thus reaches callers of the interface without
  dragging in sibling implementations. A `super` call is not a use.
- `name` edges: a string constant or annotation value that equals the binary or internal name of a project class.
- Digests in `ClassInfo` ignore debug information. Normalize known build timestamps of precompiled GSPs,
  but only in a class that is positively identified as a generated page (superclass and generated members, not the name), and
  only the timestamp field and the instruction that initializes it.
- A supertype or interface outside the project whose bytecode the scanner cannot read may contribute inherited tests, so a
  concrete class of a test source set that has one counts as a test.
- `graph.json` stores `sourcesDigest`: SHA-256 over the sorted paths and content digests of all files below the source and
  resource directories. `plan` recomputes it for the head graph and exits with 3 if it differs, because the classes
  were then not compiled from these sources. An edit in the moments between compilation and `graph` is not detected.
- **Constants (Changed):** no source heuristic. A changed constant is part of the shape digest of its class, and every
  class that inlined it has a different body digest in the head graph. The selector compares *all* class digests of base
  and head, so inlined constants are found exactly.
- `DependencyGraph.tests` lists classes that contain tests (JUnit Platform annotations, also inherited and composed, or
  `spock.lang.Specification` subclasses), not helpers or abstract bases. Nested test classes count as their top-level class.
- `graph.json` also stores the files that contributors declared, and with reasons the unanalyzable files and those with
  unknown users (`unknownUsers`). A change to a file of the last two groups escalates. An unanalyzable file may have any
  dependency, so whatever changes is treated as a change to it. The dependencies of a file with unknown users are complete,
  for example a template that nothing names, so another change matters only through its edges.
- An edge kind `<kind>@<method name and descriptor>` belongs to one method of the source class. The boot walk ignores the edge
  if the recorder did not see that method in a boot window. The Spring Boot adapter uses it for a class that computes the
  name of a template and thus depends on all of them.
- A class that the scanner cannot decide on counts as a test, and is also listed in `undecidedTests` of `graph.json`. A
  class that certainly has a test is never listed there. Undecided are: a supertype from an unknown library, an unknown
  library annotation on the class, a field, or a method, at any depth of project annotations, and what else the JUnit
  vintage engine takes: `@RunWith`, `@Ignore` on the class, or a public method `suite()` without parameters. If the
  baseline graph lists a class as a test but the baseline inventory has no report for it, the complete recording settled
  that it has nothing to run: it is neither selected nor expected by `verify`, as long as its shape digest is unchanged
  **and its task still finds its tests in the same way** (`TEST_DISCOVERY_CHANGED` in section 8). A filter that was active
  in the recording proves nothing about a run without it. With the same filter, the class stays unexpected, because a
  complete run with that filter would not run it either.
- A selected undecided class without a report passes `verify` with a notice, in scoped and full runs, if its task has the
  execution marker of this plan and the baseline inventory does not know the class as a test in any task. Any other selected
  class without a report fails the gate. The `Test` task must therefore finish and write its marker also if it
  finds no test at all, because the only selected class can be an undecided one.
- Every source set can have its own `package-info` and `module-info`. One node stands for all definitions of a name: its shape
  digest covers the class directory and digest of each, `sourceFile` is the first source, and the others are edges of kind
  `source`. Two different ordinary classes with one name are an error that names both files.
- Precompiled pages have no source file, and an edit of static HTML may leave their digest equal. The walk always starts at
  the `file:` node of a changed declared file too, not only at changed classes.

## 5. Baseline

A baseline is `coverage.json`, `graph.json`, and `receipt.json` (type `BASELINE`), all created by one green, complete,
sequential recording run on a **clean** commit `B`. The receipt seals the SHA-256 of the other two.

- **The diff always starts at `B`** (tree diff `B` to the working tree, untracked files included), not at the merge base.
  Anything else would miss changes between `B` and the merge base. `baseRef` is recorded for information only.
- `B` not available in the clone, a dirty recording, or a toolchain mismatch: `FULL`.
- Defaults: `.test-gate/baseline/`. The kill-switch defaults to `.test-gate/killswitch.json` (**Changed**: the build
  directory is not durable, `clean` would clear a tripped switch silently).

- `coverage.json` also stores `testTasks`: what decides, apart from the code of the project, which tests a task finds and
  what they run against. `discovery` has the include and exclude patterns, the filter patterns, tags, engines, test
  framework, `scanForTestClasses`, `enableAssertions`, and system properties that begin with `junit.`. `excluded` has the
  classes that the patterns leave out, because a pattern can be a closure without a comparable name. Nested classes have
  entries of their own: a helper can be a candidate although its test is not. `classpath`
  has the name and the SHA-256 of each file on the runtime class path, in order, without the outputs of the project itself.
- Every participating task must have finished in this recording. The only exception is a task that has no class to look at,
  which Gradle does not run.
- `merge` prepares the three files in the build directory and replaces the old ones only after every check. If one cannot be
  replaced, the old ones come back.

**Not compared**, because it differs between machines without a reason, or can be a secret: environment variables,
`jvmArgs`, and system properties other than `junit.*`. Values from outside the repository that `processResources` or a
generator writes into the outputs of the project are not compared either. If such a value matters to tests, keep it in a file
of the repository.

A plain SHA-256 seal detects corruption and mix-ups. It is no protection against somebody who can rewrite the files; only
the optional HMAC is (key from the environment variable `TEST_GATE_SEAL_KEY`, never on a command line or in a file).
Never call the plain seal a signature.

## 6. Boot isolation (**Changed**: method level)

Spring creates every bean at boot, so a class-level boot set would turn each service or controller edit into a full run.
The boot set therefore stores the **methods** that were entered in a boot window.

Escalate a changed class `C` when one of these holds:

1. `C` has boot methods, and one of them has a changed or missing body, or they are unknown (`*`).
2. The shape of `C` changed, and `C` or a project subtype of `C` has boot methods.
3. The shape of `C` changed, or `C` was added or deleted, and `C` has framework-visible annotations (Spring, Jakarta, or a
   project annotation that is itself annotated with one). Component scanning and auto-configuration would see it.
4. The shape of an interface or annotation type changed, and a class with boot methods depends on it directly.
5. `C` is production code, was added or deleted, and either some class names it in a string constant (edge kind `name`,
   for example `@ConditionalOnClass(name = "p.Feature")`), or no other class refers to it (it can only be discovered).
6. The body of a `<clinit>` that ran during the recording changed. A static initializer runs once per JVM, so later tests
   depend on it without a trace (code `INITIALIZER_CHANGED`). Compile-time constants are not affected: they have no body.
   A `<clinit>` that provably only fills the `$const$` fields of Groovy number literals counts as absent, also in the
   shape: the digests of the methods that use the literals contain their values.

A change that hits none of these cannot have altered what ran at boot: the boot never executed the changed bodies, and
the parts that reflection sees are the same. With `escalateOnBootSetTouch = false`, select all `contextTests` instead.

For changed non-class nodes (templates), walk backwards; reaching a class with boot methods other than constructors and
static initializers escalates. Plain setters and compiler-generated Groovy methods (`$...`, meta class access, accessors of trait
fields, `__$swapInit`) do not count as boot methods for this walk: injection runs them on every bean. A precompiled view class
with any boot method escalates.

**Views of controllers (Changed): evidence.** The walk goes from `route:controller-views/X` to `X` only if `X` or a nested class
of it has another boot method than those above, or an unknown one. All views of `X` then count as boot views, because which of them
it rendered is unknown. This holds for each adapter. A getter counts as another method, since it may do anything. Grails
interceptors and tag libraries have direct edges to their pages and never had this exemption. For GSP files with evidence of their
own, the next paragraph decides first. Known limit: a constructor or setter that renders a view itself, without another
method of the project, does not count, for controllers as for all other classes.

**GSP files (Changed): evidence instead of references.** The recorder sees each page run. The walk therefore does not start at a
changed GSP file that has a page class in both the base and the head graph (`gsp-class` edge), unless that class or a nested
class of it has a boot method. It does not matter then what refers to the file: a tag library that was only created at boot, a
class that ran at boot, or a page that ran at boot and skipped a conditional include. A partial or layout that was rendered as
part of another page at boot has boot methods of its own, and a page that gets a new include is itself changed.
References still decide for added, deleted, renamed, and unanalyzable pages, for pages that a class may read as text, and for all
other template engines. The Grails adapter adds `class:X -> file:<page>` of kind `reads` next to `renders` if `X` or a nested
class has a string constant with `.gsp` or `grails-app/views`; rendering needs neither. Known limit: code at boot that reads the
text of a page without such a constant, for example through a page locator, is not seen.
Precompiled (`gsp_*`) and run-time compiled pages are the same here, because the merger translates the names.

**Context detection (Changed).** The agent observes Spring itself; there are no listeners, customizers, or `spring.factories` of
ours, because tests can replace and reorder those. The methods that it observes are the rows of one table (below). Three
rows are about the contexts of the TestContext framework:

- `LOAD`: `loadContext(MergedContextConfiguration)ApplicationContext`. At run time only objects that implement
  `CacheAwareContextLoaderDelegate` count, since context loaders have the same signature. Hit or miss is what Spring's
  own lookup returned (**Changed**): the delegate of Spring calls `ContextCache.get(MergedContextConfiguration)` first,
  and the transformer passes the result of that call on. A context is a hit, null is a miss. The recorder asks neither
  the delegate nor the cache anything, so a context cache of the project is never called by it
  (`theRecorderCallsNoMethodOfAContextCacheOfTheProject`). A `loadContext` that does not contain this call, as that of
  a delegate of the project, says nothing: each of its loads is a miss. A miss is a boot window from the answer to the
  exit, also by exception. It contains evictions, pauses, parent contexts (nested windows), Spring Boot runners, and
  failed starts. A hit must return a context that an observed load has made, and a load must have heard from the cache
  if its method asks it; otherwise the recording is uncertain.
- `SWITCH`: `restart()V` and `pause()V` of every class (an override in a subclass that names no type of Spring is
  observed too). Spring 7.0 and 7.1 run application code during a hit only through these two, called by the context
  cache. Inside a hit, and while the cache answers, they are windows; an ordinary hit has none, so background threads
  of a test stay out of the boot set.
  Outside of a load (pause mode `always` after a class, `@DirtiesContext`) pausing and closing belong to the running test.
- `MANAGER`: the constructors of `TestContextManager`, only for the checks.

The running test class is the context user. We never load a context, so the order of everything stays as it is without us.

**What the recorder asks (Changed).** The recorder calls no method of an object of the application, and that includes
`equals`, `hashCode`, and `toString`. The key of a context is a `MergedContextConfiguration`, which asks the
`ContextCustomizer`s of the project when it is compared or hashed; so the recorder puts no key into a table and compares
none (`theRecorderCallsNoMethodOfTheKeyOfAContext`). A window has an id that the recorder counts itself (`load-1`,
`container-1`). Contexts, containers, configurations, and class loaders are compared by identity and held weakly. A
type is found by its name among the superclasses and interfaces that the JVM has loaded with a class, without a class
loader. An exception that is not of the JDK is named by its class, without its text. What remains:

- methods that a class of Spring declares: `isActive()` and `getBeanFactory()` of a context, each only if the class of
  Spring declares the method that the context has, and `AotDetector.useGeneratedArtifacts()`. No lock of the recorder is
  held meanwhile;
- `isDone()` and `whenComplete` of a future of the JDK (rule 6 below);
- the fields of the test context objects of Spring, which are read and not called;
- class loaders: the loader of a project class for the class files of its supertypes as resources and for the question
  whether it sees the recorder, both while that loader defines the class, and the loader of the TestContext framework
  for the class `AotDetector`;
- JUnit Platform and Spock, for the test class of what runs.

A consequence for the statistics: `reboots` counts a boot for a configuration object that has booted before, which is
the same test class once more, for example after `@DirtiesContext`. A context that the cache has evicted and that
another test class boots again counts in `boots` and in `evictions`, because only the classes of the project could say
that the two configurations are equal (`returningToAnEvictedContextIsABootAndAnEviction`).

**What a framework keeps (Changed, replaces the keep windows of containers alone).** The principle: the result of project
code that a framework may keep beyond the test class belongs to the boot set as well, with everything that this code
calls. A later test class gets what was kept without entering the code that made it, so nothing in its recording shows
that it depends on that code: a `@Lazy` bean behind an `ObjectProvider`, the object of a factory bean, a bean of a scope
that lasts as long as a thread, the result of a `@Cacheable` method, the answer of an argument resolver to the question
whether it supports a parameter, a constraint validator that was initialized once. The same holds for project code
that decides whether a result is kept and under which key, before or after the code that makes it: the veto of a
cache entry (`unless`) runs only when Spring writes the entry, so a later test class that gets the entry never asks it.

A keep window is one call, on any thread, of a method of the table. The rules:

1. While a keep window is open anywhere, every hit of every thread goes to the running test classes as always and to
   the boot set as well. Open windows are counted. No thread and no context is matched to a test.
2. A boot window wins: inside of it, hits go to the boot set only, as before.
3. The window of a **container** has one exception. A container is a bean factory, an application context, or a Spring
   Boot application; it is the receiver of the call. A container that provably served one test class adds nothing to
   the boot set: no test class ended between its first window and its destruction (`DESTROY`). With the first test class
   that ends while it lives, a container is kept for good, with all that it made before, and the test classes of its
   windows are context users (`contextTests`). At the end of the recording, an undecided container counts as kept.
   A kept container that no load of the TestContext framework hands out (a context in a static field, an application
   that a test started and left open) has no list of its readers. So while one lives, every test class that runs is a
   context user (**Changed**): those that are open when it becomes kept, and each one that starts until it is
   destroyed (`aTestClassThatRunsWhileAKeptContainerLivesUsesIt`,
   `aCallbackInAClassThatOnlyReadsASharedContextBelongsToTheBootSet`). A container that was made inside of such a load
   belongs to the context of that load, whose users Spring names with each `loadContext`.
4. The window of an **object that nothing sees end** (a conversion service, an event multicaster, a proxy, a cache, an
   object mapper, a validator factory, a servlet, the URL mappings) is always in the boot set, also if the object
   belongs to a context that ends with its test class. A test class of such a window is a context user if project code
   ran in the window.
5. A **callback** window is the net for libraries that the table does not know. It has a paragraph of its own below.
6. **What a window returns (Changed).** A window ends when its method returns. A result whose value is made after that
   would get it from code that the window never saw. So the result of every window that can put hits into the boot
   set goes through one place, `ContextLoads.returned`: of a callback, of an object row, and of a container row whose
   method returns an object, also when the window is nested in another one of its thread. A call that is no window
   and is inside of none has no such check: its result is the business of whoever called.
   - A result of the exact class `java.util.concurrent.CompletableFuture` that is not done keeps every enclosing window
     that can decide its fate open until it completes, normally or not, on whatever thread: a boot, the restart of a
     context, or an object window stands for all of them, while nested containers and callbacks each count on their own
     (`aFutureFollowsEveryEnclosingWindow`). So a container that a boot makes for itself and destroys does not end the
     window of a future that it returned (`whatCompletesAFutureOfATemporaryContainerOfABootBelongsToTheBootSet`).
     What completes it is in those windows. The recorder registers first after the return, so what the library attaches
     after the return runs inside of the window too. A future that never completes keeps its windows open to the end of
     the recording.
   - Every other asynchronous result cannot be followed. The types are known by name, through the superclasses and
     interfaces of the result, and no library is needed: `Future` (covering Guava `ListenableFuture`, Netty `Future`,
     and `grails.async.Promise`), `CompletionStage`, and `Flow.Publisher` (covering SmallRye Mutiny `Multi`) of the JDK,
     `org.reactivestreams.Publisher` (covering Reactor `Mono`, `Flux`, and `ParallelFlux`), `kotlinx.coroutines.Job`
     (covering `Deferred`), `kotlinx.coroutines.flow.Flow`, `kotlin.coroutines.intrinsics.CoroutineSingletons` (what a
     suspended function returns), `ObservableSource`, `SingleSource`, `MaybeSource`, and `CompletableSource` of RxJava
     2 and 3, `io.smallrye.mutiny.Uni`, and `scala.concurrent.Future`. A future of the JDK that says that it is done is
     fine. No other object is asked anything.
   - Such a result makes the recording uncertain **only if its window belongs to the boot set**, by the same rule
     that decides about the hits: at once in a boot and in an object window, for a container if any enclosing container
     is kept, and for a callback if a test class of the window or any carried opener of the window is a context user at
     the end. The recorder notes the doubt at the segment that runs (`uncertainIfKept`, while every enclosing window is
     still open), and the shard lists it if that segment counts for the boot set. A test class without anything that is
     kept may therefore call a reactive callback, and so may a container that ends with its test class.
   - Not windows, and so never uncertain for this reason: an `@Async` method, a controller that returns a
     `CompletableFuture` or a `Mono`, a `WebClient` call of a test, a bean that is made for every caller
     (`anAsynchronousMethodStaysWithTheTests`, `controllersWhoseResultsAreMadeLaterStayWithTheTests`,
     `whatSpringAsksAReactiveContractForAnExchangeStaysWithTheTests`).
   - The reason names where it came from: the callback as `a.b.Type.method`, or the row and the method of the framework,
     and with them the bean (`SINGLETON`) or the cached method, where the thread is inside of the cache aspect for
     one. It names the asynchronous type and the class of the result; the name of a hidden class is cut before the
     part that differs from run to run. For example: `The operation CACHED_METHOD
     org.springframework.cache.interceptor.CacheAspectSupport.invokeOperation, for the cached method a.b.Streams.reactive,
     returned a org.reactivestreams.Publisher of the class reactor.core.publisher.MonoSupplier, whose value may be made
     after the method has returned: the recorder cannot follow that`. The reason of a callback ends with the hint to
     name the contract as `a.b.Type.method` in `testGate.policy.perCallCallbacks` (section 10) if its library asks each
     time.
   - Tests: `whatCompletesAFutureThatACallbackReturnedBelongsToTheBootSet` (the loader of an asynchronous cache of
     Caffeine, with a value that another thread makes and with one that the test completes),
     `whatCompletesAFutureStartedAtBootDuringAPlainTestBelongsToTheBootSet` and
     `whatCompletesAFutureStartedByAContextUserDuringAPlainTestBelongsToTheBootSet` (boot-warm and lazy-warm futures
     completing while an unrelated plain test runs between two context tests),
     `whatCompletesAFutureInAPlainTestStaysWithThatTest` (precision control: a future that completes in its own plain
     test stays scoped), `whatCompletesAFutureThatIsABeanBelongsToTheBootSet`,
     `aBeanWhoseValueCannotBeFollowedIsUncertain`,
     `aCallbackWhoseResultCannotBeFollowedIsUncertainWhereSomethingIsKept`,
     `aCallbackWhoseResultCannotBeFollowedIsNoProblemWhereNothingIsKept`,
     `aResultOfACacheThatIsMadeLaterAndCannotBeFollowedIsUncertain`,
     `aFutureReturnedByACallbackBelongsToTheBootSetEvenDuringAPlainTest`, `aFutureFollowsEveryEnclosingWindow`,
     `aCallbackThatOutlivesItsTestClassKeepsItsOpeners`, `aFutureThatCompletesInItsOwnPlainTestStaysScoped` in
     `RecorderStateTest`, and `AsynchronousTest` for the names. The mutant
     `wish-from-another-book` of the Spring sample edits what a delayed executor runs for such a loader, and is a full
     run. The loader is a bean that the cache gets injected, so no reference in the code leads from the cache to
     what the loader runs: of the two test classes that read the wish in one context, only the first one runs it, and
     only the boot set says that the second one depends on it.

**The table of observed operations.** `Operation` in `test-gate-runtime` is the only list. `ContextLoadTransformer` reads
it to add the calls to the recorder, and `ContextLoads` reads it for the checks that an operation could be observed, so
the two cannot differ. A row has the class that declares the method, or none; then every class with such a method
counts, also one of another library or of the project. It has the method names and the descriptor, in which `*` stands
for any text. It says which type must be visible: either the signature alone identifies the operation, and then a class
with the method that cannot call the recorder makes the recording uncertain, or the receiver must be of a named type at
run time (`BeanFactory`, `ConfigurableApplicationContext`). And it names the check that needs the row.

| Row | Declared by | Method | Window, and what is kept |
|---|---|---|---|
| `LOAD` | any class | `loadContext(MergedContextConfiguration)ApplicationContext`, with the result of its call of `ContextCache.get(MergedContextConfiguration)` | boot, on a miss |
| `SWITCH` | any class | `restart()V`, `pause()V` | boot, inside a hit and while the cache answers |
| `MANAGER` | `TestContextManager` | constructors | none |
| `SINGLETON` | any class | `getSingleton(String, ObjectFactory)Object`, with the name of the bean for the reasons | container: a singleton |
| `OBJECT` | any class | `getObjectFromFactoryBean(FactoryBean, ...)Object` | container: the object of a factory bean, until Spring says that it does not keep it |
| `OBJECT_TYPE` | any class | `getTypeForFactoryBean` with any parameters, returning a type of Spring | container: what a factory bean says about its object |
| `QUESTION` | any `BeanFactory` | `isSingleton(String)Z`, `isPrototype(String)Z` | container: the same, and the names of the beans of a type |
| `SCOPED_BEAN` | any class | `doGetBean(String, Class, Object[], boolean)Object`, from its call of `Scope.get(String, ObjectFactory)` | container, which is the bean factory: a bean of another scope than singleton and prototype |
| `CREATED` | any `BeanFactory` | `createBean(Class, ...)Object`, `autowire(Class, ...)Object` | container: an object that a caller has made by class, to keep it |
| `MERGED_DEFINITION` | `AbstractAutowireCapableBeanFactory` | `applyMergedBeanDefinitionPostProcessors(RootBeanDefinition, Class, String)V` | container: what the post processors did to the definition of a bean, once, also for a bean that is made for every caller |
| `REFRESH` | any `ConfigurableApplicationContext` | `refresh()V` | container |
| `RUN` | any class | `run(String[])ConfigurableApplicationContext` | container: a Spring Boot application |
| `DESTROY` | any class | `destroySingletons()V`, `destroyBeans()V` | the end of a container |
| `ARGUMENT_RESOLVER`, `OTHER_ARGUMENT_RESOLVER` | `HandlerMethodArgumentResolverComposite` of Spring Web, and any class | `getArgumentResolver(MethodParameter)`, from its first call of `supportsParameter(MethodParameter)Z` | object: which resolver supports a parameter |
| `CONVERTER` | `GenericConversionService$Converters` | `find(TypeDescriptor, TypeDescriptor)` | object: which converter converts one type to another |
| `FORMAT_PRINTER`, `FORMAT_PARSER` | `FormattingConversionService$AnnotationPrinterConverter` and `$AnnotationParserConverter` | `convert(Object, TypeDescriptor, TypeDescriptor)Object`, from its call of `AnnotationFormatterFactory.getPrinter` or `getParser` | object: the printer or the parser for an annotation and a type |
| `LISTENERS` | `AbstractApplicationEventMulticaster` | `retrieveApplicationListeners(ResolvableType, ...)Collection` | object: which listeners get an event of a type from a source of a type |
| `ADVICE` | `DefaultAdvisorChainFactory` | `getInterceptorsAndDynamicInterceptionAdvice(Advised, Method, Class)List` | object: which advice applies to a method of a proxy |
| `CACHE` | `CacheAspectSupport` | `execute(CacheOperationInvoker, Object, Method, Object[])Object`, from the result of its call of `CacheOperationSource.getCacheOperations(Method, Class)` | object: everything that decides what a cache gets for a method with `@Cacheable` or `@CachePut`, from the operations to the write |
| `CACHED_METHOD`, `CACHE_EVALUATION`, `CACHE_PUT`, `CACHE_EVICTION` | `CacheAspectSupport` and its `CachePutRequest` | `invokeOperation(CacheOperationInvoker)Object`, `evaluate(Object, CacheOperationInvoker, Method, CacheOperationContexts)Object`, `performCachePut(Object)V`, `performCacheEvicts(List, Object)V` | object: the parts of the same decision that Spring may run after `execute` has returned, when a future is complete, and the condition and the key of an eviction |
| `JCACHE_RESULT` | `CacheResultInterceptor` | `invoke(CacheOperationInvocationContext, CacheOperationInvoker)Object` | object: the result of a method with `@CacheResult`, with its key generator and its cache resolver |
| `CONSTRAINT_VALIDATOR` | `AbstractConstraintValidatorManagerImpl` of Hibernate Validator | `createAndInitializeValidator(...)ConstraintValidator` | object: a validator, and what its `initialize` did |
| `SERVLET`, `FILTER` | any class | `init(ServletConfig)V`, `init(FilterConfig)V` | object: a servlet or a filter that is initialized with the first request |
| `SERIALIZER`, `DESERIALIZER`, `SERIALIZER_2`, `DESERIALIZER_2` | `SerializationContext` and `deser.DeserializerCache` of Jackson 3, `SerializerProvider` and `deser.DeserializerCache` of Jackson 2 | `_createAndCache*` | object: the serializer or the deserializer of a type |
| `SERIALIZER`, `DESERIALIZER_CONTEXT`, `SERIALIZER_2`, `DESERIALIZER_CONTEXT_2`, `DESERIALIZER_TYPE_2` | `SerializationContext` and `DeserializationContext` of Jackson 3, `SerializerProvider`, `DeserializationContext`, and `deser.BasicDeserializerFactory` of Jackson 2 | `handle*Contextualization`, `findTypeSerializer`, `findTypeDeserializer`, and for Jackson 3 `findPropertyTypeSerializer`, `findPropertyTypeDeserializer`, `findPropertyContentTypeDeserializer` | object: what Jackson asks after it has a serializer or a deserializer and then keeps with the one that asked: which one to use for a property or a root value (`createContextual`), and the resolver of the type ids of a base type |
| `URL_MAPPING` | `DefaultUrlMappingsHolder` of Grails | `matchMapping(UrlMapping, ...)UrlMappingInfo` | object: which mapping matches an address, with the constraints that it asked |

A row with a class is observed only as a whole (**Changed**): the class must have a method for **each** method name
of the row, and each such method must contain every call inside of it that the row needs (`Inside.required`). One
validation says so, `ContextLoadTransformer.problems`, and both sides use it. At run time each of its findings makes
the recording uncertain and names the row, the method, and the missing call or name, so a version of a library that
renames one of several methods, or a call inside of a method, does not go half observed
(`aClassThatLacksAPartOfItsRowMakesTheRecordingUncertain`, with `getCacheOperations` renamed in the cache aspect and
`findPropertyTypeSerializer` renamed in Jackson). `OperationTest` asks the same question about the class files of the
lowest and of the newest versions that the tests use (Spring Framework 7.0.11 and 7.1.0, Spring Boot 4.1.3 and 4.2.0,
Jackson 3.1.5 and 3.3.1, Jackson 2.21.9 and 2.23.1, Hibernate Validator 9.1.6, the URL mappings of Grails 8.1.1 and
9.0.0-M1, Servlet API 6.1.0), and fails if a row is not observed there. The exceptions are explicit in the table:

- Two calls inside are not required, because the recorder is on the safe side without them: a `loadContext` without
  the question to the context cache is a boot each time, and a `getObjectFromFactoryBean` without an answer about the
  singleton keeps its object.
- The names of a row without a class are alternatives, and a class may have only some of them (`destroySingletons` and
  `destroyBeans` are in different classes of Spring). A method of such a row that lacks a required call is another
  method with the same signature and is not the operation: `doGetBean` without the question to a scope,
  `getArgumentResolver` without `supportsParameter`. It is left uninstrumented and does not mark its class as observed
  (`aMethodThatKeepsOnlyAfterACallIsObservedOnlyWithThatCall`). For the bean factory of a context that the TestContext
  framework loads, the checks below still require that every class that declares such a method was observed.

The rows `SERIALIZER_2`, `DESERIALIZER_CONTEXT_2`, `DESERIALIZER_TYPE_2`, `JCACHE_RESULT`, `OTHER_ARGUMENT_RESOLVER`,
and `FORMAT_PARSER` are tested in this way only; the others also have a test with test classes that share what is
kept (`RecordedBootTest`). `URL_MAPPING` has the mutant `tracking-code-rule` of the Grails sample, and the veto of a
cache entry has the mutant `samples-run-low-sooner` of the Spring sample.

Details that follow from the rules:

- The rows bracket the choice and not the use. `resolveArgument`, `convert`, `onApplicationEvent`, `isValid`, the advice
  of a proxy, and writing with a serializer run for every call and stay with their tests. Spring asks the resolvers only
  about a parameter that it does not know, so the window opens at the first question; a known parameter costs no window.
- Spring decides inside `getObjectFromFactoryBean` whether it keeps the object, with `FactoryBean.isSingleton()` and
  `containsSingleton(String)`. The transformer passes each of these two results on (`objectKept(boolean)`), and a `false`
  ends the window at once. So an object that is made for every caller stays with its test, also for a factory bean that
  is a prototype itself, and the recorder never asks a factory bean anything.
- To match types, a bean factory asks a factory bean what it makes and whether that is a singleton, creates a factory
  bean that it does not have yet, and remembers the names of the beans of a type. `OBJECT_TYPE` and `QUESTION` contain all
  of that, so a factory bean that does its work in `getObjectType()`, in `isSingleton()`, or in its constructor is
  covered like one that does it in `getObject()`. This has a price: Spring asks before it knows that a factory bean keeps
  nothing. Of a factory bean that makes an object for every caller, the constructor, `getObjectType()`, and
  `isSingleton()` are therefore in the boot set, and only `getObject()` and what it calls stay with the test
  (`aFactoryBeanForEveryCallerIsAskedBeforeSpringKnowsThatItKeepsNothing`).
- Spring asks a scope for its bean inside `doGetBean`. The window opens at that call, so a singleton or a prototype has
  none. The bean factory is the container: a scoped bean of a context that ends with its test class stays with that
  class. The exact class `org.springframework.web.context.request.RequestScope` gets no window, because its beans end
  with the request (mutant `basket-without-a-sample`). The scope of a session and every other scope get one.
- The cache aspect decides in several steps what a cache gets, and project code can take part in each: the condition
  and the key of the lookup (SpEL, a `KeyGenerator`, a `CacheResolver`) before the method, then the method, then for
  each write the condition, the veto (`unless`), and the key, which may use the result. Spring asks the first two for
  every call, but the veto and the key of a write only when it writes, in `CachePutRequest.performCachePut`. So the
  whole call of `execute` is one window (**Changed**), from the moment at which Spring has found the cache operations
  of the method: with `@Cacheable`, `@CachePut`, `@Caching`, and `sync = true`
  (`whatDecidesAboutAnEntryOfACacheBelongsToTheBootSet`). With no operations, or with evictions alone (`@CacheEvict`),
  `execute` is no window. Operations that are no collection of the JDK count as keeping.
- A method that only evicts keeps nothing, so its body stays with its test, like the deletion of a row. The condition
  and the key of the eviction decide what stays in the cache and are a window (`CACHE_EVICTION`).
- A cached method that returns a `CompletableFuture` gets its value later, and Spring then asks the veto and writes on
  the thread that completes it. Rule 6 keeps the window open until then, and `CACHE_EVALUATION` and `CACHE_PUT` are
  windows of their own for what Spring does after that. Every path of the cache aspect that runs the method goes
  through `invokeOperation` (`CACHED_METHOD`), also the reactive ones, so what the method returned is checked there
  and the two rows for the reactive handler are gone (**Changed**). The whole call of `execute` and the evaluation
  have no check of their own: they return what the method returned or what the cache had.
- Jackson asks project code also after it has built a serializer or a deserializer: `createContextual` says which one
  to use for a property or a root value, and the resolver of the type ids of a base type is created and initialized.
  The object that asked keeps the answer (`whatJacksonAsksAfterItHasMadeASerializerBelongsToTheBootSet`).
- A bean factory shows the definition of a bean to its `MergedBeanDefinitionPostProcessor`s once, when it first
  creates the bean, also for a prototype. The method has no result, so it is no callback, and the creation of a
  prototype is no window; `MERGED_DEFINITION` is (`whatAPostProcessorDoesToTheDefinitionOfABeanBelongsToTheBootSet`).
- A formatting conversion service asks an `AnnotationFormatterFactory` for a printer or a parser inside of a
  conversion, once for an annotation and a type. The window opens at that question, so a conversion that knows its
  printer costs no window (`theFactoryOfAPrinterForAnAnnotationBelongsToTheBootSet`).
- What a Spring Boot application made in `run` shares the fate of the context that `run` returned. A failed start counts
  as kept.
- A container that is destroyed inside its own window, for example by a failed refresh, is decided at that point. What
  remains of the window counts as kept.
- A window that begins in one test class may end in another one or after the last. A container that makes something
  again after its destruction is a new container.

**Callbacks.** A miss of this kind needs three things: project code that only a library calls, so that the graph has no
caller of the project; a result that the library keeps; and a later test class that gets the result. For the libraries
that the table does not know, `Callbacks` finds in every project class the methods that override a method of a library
and return a value. The library type is any supertype that belongs neither to the project nor to the JDK; supertypes
are read as class files through the loader of the class, and one that cannot be read makes every candidate of the class
a callback. Static, private, and abstract methods and constructors are no candidates. The entry instrumentation gives
each callback a window that begins before the hit and ends with every return and every exception. Inside another
callback of the same thread it adds nothing.

The library type may also come from a subclass (**Changed**): in `Loader extends Lookup implements CacheLoader`, the
method `Lookup.load` serves the library although `Lookup` names no type of it. So the supertypes of every class file
of the project are read once, before the first class is instrumented, and a method is a callback too if a type of a
library above any subclass in the project declares it (`aMethodThatASubclassGivesToALibraryIsACallback`). A class
file of the project whose supertypes cannot be read makes the recording uncertain. Class loaders are told apart by
identity, since a loader can define `equals` (`loadersAreToldApartByIdentity`).

A callback window goes to the boot set if a test class of the window, or any test class that opened the window before
it outlived its class, is a context user at the end of the recording. A callback window that is still open when the
next test class starts (on another thread, or because it returned a `CompletableFuture` that completes later) is
decided there, by one rule (**Changed**): the test class that ran last is carried as an opener until all open callback
windows have closed, and a window that is open before the first test class belongs to the boot set until then. That
covers a window that outlives its test class, one that was opened between two test classes, and one that a boot
opened, since a boot runs inside of the test class that asked for the context. Segments with different carried
openers are not merged (`aCallbackThatOutlivesItsTestClassKeepsItsOpeners`). `CallbackWindowModelTest` (**New**)
plays 12,000 random orders of test classes, gaps, boots, callback windows that end on other threads, and hits against
this rule, with fixed seeds: a hit while a window is open is in the boot set if a test class that opened one of the
open windows, or the test class that runs, uses a context at the end. A hit with no window open is not, unless it
ran before the first test class or in a boot, and neither is a hit in a window if no test class since the last moment
without an open window uses a context: what is carried ends with the last window. Otherwise the library
object is taken to end with the test class that made it, and the hits stay with the test classes.

No callbacks are:

- a method that only a type of the JDK declares (`Supplier.get`, `Comparator.compare`, `toString`);
- a method without a result;
- a lambda, a method reference, and a Groovy closure. They are methods of the class that makes them, or override
  nothing that a library declares;
- what the Groovy compiler writes: the methods of `GroovyObject`, `$getStaticMetaClass`, the bridges of a trait
  (`@Traits.TraitBridge`), and the accessors of the fields of a trait (`$Trait$FieldHelper`);
- three more kinds of methods that the Groovy compiler writes and that have no code of the project (**Changed**): the
  bridge to a method of a trait of a library with its erased variant (`save`, `insert`, and `merge` of a GORM entity,
  `getGrailsApplication` of an interceptor), and the generated getter that only reads a field of its object. The
  bridge to a method of a trait of the project stays a callback, because the code of that trait is code of the project
  (`aBridgeToAMethodOfATraitOfALibraryIsNoCallback`, `aBridgeToAMethodOfATraitOfTheProjectIsACallback`,
  `aGetterThatTheCompilerWroteForAFieldIsNoCallback`);
- the contracts of the list `EACH_TIME` in `Callbacks`, which a library asks every time and whose result it does not
  keep beyond the call: `Script.run` and every method of a `GroovyPage`, `FactoryBean.getObject` (decided by `OBJECT`),
  `Converter.convert` and `GenericConverter.convert`, `HandlerMethodArgumentResolver.resolveArgument`,
  `HandlerMethodReturnValueHandler.supportsReturnType`, of an `HttpMessageConverter` and its generic and smart
  variants `canRead`, `canWrite`, and `read`, of an `AbstractHttpMessageConverter` also `supports`, `readInternal`,
  `getDefaultContentType`, and `getContentLength`, `RowMapper.mapRow`, `ResultSetExtractor.extractData`, the
  callbacks and creators of statements of a `JdbcTemplate` (`ConnectionCallback`, `StatementCallback`,
  `PreparedStatementCallback`, `CallableStatementCallback`, `PreparedStatementCreator`, `CallableStatementCreator`),
  `TransactionCallback.doInTransaction` (blocking and reactive), `ValueDeserializer.deserialize` of Jackson 3 and
  `JsonDeserializer.deserialize` of Jackson 2, `ConstraintValidator.isValid`, `MethodInterceptor.invoke`,
  `HandlerInterceptor.preHandle`, `before` and `after` of a Grails interceptor, and of the reactive stack of Spring,
  Spring Security, and Spring Data: `WebFilter.filter`, `WebHandler.handle`, `WebExceptionHandler.handle`,
  `HandlerFunction.handle`, `HandlerFilterFunction.filter`, `ExchangeFilterFunction.filter`,
  `HandlerMethodArgumentResolver.resolveArgument` and `SyncHandlerMethodArgumentResolver.resolveArgumentValue` (both
  WebFlux and reactive messaging), `HandlerMapping.getHandler`, `HandlerAdapter.supports` and `handle`,
  `HandlerResultHandler.supports` and `handleResult`, `DispatchExceptionHandler.handleError`,
  `WebSocketHandler.handle`, the fifteen per-exchange handler and response methods of WebFlux
  `ResponseEntityExceptionHandler`, `HttpMessageReader.read` and `readMono`, `HttpMessageWriter.write`,
  `Decoder.decode` and `decodeToMono`, `Encoder.encode`, Spring Security's
  `ServerAuthenticationConverter.convert`, `ServerAuthenticationSuccessHandler.onAuthenticationSuccess`,
  `ServerAuthenticationFailureHandler.onAuthenticationFailure`, `ServerAuthenticationEntryPoint.commence`,
  `ServerAccessDeniedHandler.handle`, `ServerLogoutHandler.logout`, `ServerLogoutSuccessHandler.onLogoutSuccess`,
  `ServerWebExchangeMatcher.matches`, `ReactiveAuthorizationManager.authorize` and `verify`,
  `ReactiveUserDetailsService.findByUsername`, `ReactiveAuthenticationManager.authenticate`, and
  `ServerSecurityContextRepository.load` and `save` (**Changed**: these four are new), and Spring Data's
  `ReactiveAuditorAware.getCurrentAuditor`. An entry is a claim about a library, with these grounds in its bytecode
  (Spring Framework 7.0.11 and 7.1.0, Spring Boot 4.1.3 and 4.2.0, Spring Security 7.1.3 and 7.2.0, Spring Data
  Commons 4.1.3 and 4.2.0): `HandlerMethodReturnValueHandlerComposite.selectHandler` has no cache;
  `AbstractMessageConverterMethodArgumentResolver.readWithMessageConverters` and `writeWithMessageConverters` of its
  subclass ask the converters in a loop for every message; `JdbcTemplate.query` and `execute` return what the
  extractor or the callback returned; `TransactionTemplate.execute` and `TransactionalOperatorImpl.execute` return what
  the callback returned; `DefaultWebFilterChain` calls the next filter and then the handler for every exchange;
  `ExceptionHandlingWebHandler.handle` asks its exception handlers for every failed exchange; `DispatcherHandler` holds
  plain lists with no cache and asks `HandlerMapping`, `HandlerAdapter`, `HandlerResultHandler`, and
  `DispatchExceptionHandler` for every exchange; `HandlerFunctionAdapter.handle` calls the handler function for every
  request; `HandlerFilterFunction.apply` and `ExchangeFilterFunction.apply` return a function that calls `filter` for
  every request; `HandlerMethodArgumentResolverComposite` caches only `supportsParameter` (observed by
  `OTHER_ARGUMENT_RESOLVER`) and calls `resolveArgument` or `resolveArgumentValue` per invocation;
  `WebSocketHandlerAdapter.handle` delegates per upgrade; WebFlux `ResponseEntityExceptionHandler` delegates per
  exception; `HttpMessageReader`, `HttpMessageWriter`, `Decoder`, and `Encoder` read, write, decode, and encode methods
  are called per message; `AuthenticationWebFilter`, `ExceptionTranslationWebFilter`, `AuthorizationWebFilter`,
  `LogoutWebFilter`, and `MatcherSecurityWebFilterChain` call their reactive security strategies per exchange with no
  cache; `UserDetailsRepositoryReactiveAuthenticationManager.retrieveUser` asks the user service for every sign-in
  with a password; `AuthenticationWebFilter` asks its authentication manager for every exchange for which its
  converter has an authentication, and gives the security context of a sign-in to the repository;
  `ReactorContextWebFilter` asks the repository to load for every exchange;
  and `ReactiveAuditingHandler.getAuditor` calls `ReactiveAuditorAware.getCurrentAuditor` on every creation or
  modification with no cache. Methods that the framework asks once and keeps stay excluded: `supportsParameter`,
  `Encoder.encodeValue` (**Changed**: `DefaultRSocketRequesterBuilder.getSetupPayload` asks it for the data of the
  setup frame when a requester connects, once for a connection that later test classes go on using),
  `WebSocketHandler.getSubProtocols`, `ResponseEntityExceptionHandler.getMessageSource`, the media and MIME type
  getters of converters, readers, writers, decoders, and encoders (`DecoderHttpMessageReader`, `EncoderHttpMessageWriter`),
  and `canRead`, `canWrite`, `canDecode`, and `canEncode` on reactive readers, writers, decoders, and encoders (called
  and kept by `BaseCodecConfigurer.DefaultCustomCodecs` and `HttpMessageWriterView`). `RecordedBootTest` shows for the
  entries of Spring, Jackson, and Hibernate Validator that a later test class enters the method and that it is not in
  the boot set (`whatAJdbcTemplateAndATransactionTemplateAskStaysWithTheTests` for `mapRow`, `extractData`, and
  `doInTransaction`, `whatSpringAsksAMessageConverterForARequestStaysWithTheTests`,
  `theChoiceOfAnArgumentResolverBelongsToTheBootSet` for the return value handler,
  `theConstructionOfADeserializerOfJackson2BelongsToTheBootSet`,
  `whatSpringAsksAReactiveContractForAnExchangeStaysWithTheTests`, and
  `webFluxArgumentResolverExceptionAdviceDecoderAndReactiveTxStayWithTheTests`). Without an entry, a reactive contract
  returning a publisher would make every recording of a project with such a class and a shared context uncertain under
  rule 6. `whatSpringSecurityAsksAReactiveApplicationForAnExchangeStaysWithTheTests` (**New**) shows it for a reactive
  application with Spring Security, in both lanes: the user service, the matcher of the guarded paths, the
  authorization manager, the entry point, the handler for a denied exchange, a sign-in of its own with converter,
  authentication manager, success handler, and failure handler, the security context repository, and the two
  handlers of a sign-out are entered by the second test class, the boot set has only their constructors, and the
  recording is certain.

  Every entry that names a type is also held against the class files of the libraries of both lanes (**New**,
  `EachTimeContractsTest` with `ContractCallers`; the jars come through the test dependencies of the runtime module):
  the type declares the method so that a subclass can override it; a class that the test names for the entry asks it;
  a class of a project that implements the contract directly has no callback left for the method, while it has one
  for a contract that was refused; and no method that asks keeps the answer in a way that the scan sees. The scan
  follows an answer inside of the class that asked: through local variables and casts, through the methods of that
  class and of its supertypes and subtypes that return it or get it as an argument, through a call that makes a
  publisher, a future, an optional, or a function of it, and through a lambda or a method reference that asks. A
  lambda or a method reference of the class that is handed to a call together with an answer gets the answer too, as
  with `doOnNext` or `thenAccept` (**Changed**). It reports an answer that is written to a field; one that is stored
  in an array, a collection, or an atomic reference of `java.util`, a `ThreadLocal`, or a `VarHandle` that was read
  from a field; and one that gets an operator of Reactor that remembers (`cache`, `share`, `replay`). A method that
  asks or gets an answer and whose code cannot be followed fails the test, and all class files of a multi-release jar
  are read. It does not see an answer that is passed to another class, or returned to one, and kept there, also in a
  cache class of the library; one that is wrapped into another object, or put into an array or a collection that is
  stored later; a store that a method hands out (`cache().put`, the attributes of a session); an answer that only
  decides what is kept, as a boolean does; a call by reflection; and a caller outside of these jars. So it is a net
  below the reading of the callers,
  and no proof: of what an RSocket requester does with `Encoder.encodeValue` it reports nothing. Ten findings were
  read in the code of both lanes and stay, each with its reason in the test: `FactoryBeanRegistrySupport`, which
  `OBJECT` decides; `AuthenticationConfiguration.getAuthenticationManager`, whose factory bean is one that it made
  itself; and the form data and the multipart data that `DefaultServerWebExchange` and the exchange of
  `DefaultServerRequestBuilder` keep of their own request (`HttpMessageReader.readMono` with `cache`).
  `theScanFindsWhatSpringKeepsOfContractsThatAreNotOnTheList` (the singletons of a bean factory, the reason of a
  response status) and `theScanReportsAnAnswerInAFieldOrInACollectionAndNotAQuestionThatIsKept` show what the scan
  finds. The entries that no fixture of `RecordedBootTest` enters, among them the statement callbacks and creators of
  a `JdbcTemplate`, `canWrite` of an `HttpMessageConverter`, the contracts that `DispatcherHandler` asks,
  `WebSocketHandler.handle`, the readers and writers of messages, and `ReactiveAuditorAware`, are on the list by the
  reading of the callers and by this scan alone. For
  `GenericConverter.convert` the scoped mutant `printed-coupon-in-small-letters` of the Spring sample shows it, for
  `RowMapper.mapRow` the scoped mutant `label-without-the-kind`, and for pages and the interceptors of Grails the
  scoped mutants `leaf-view`, `admin-token-check`, and `admin-checker-name` of the Grails sample do.
  `UserDetailsService.loadUserByUsername`, `Encoder.encodeValue`, `ReactiveHealthIndicator.health` and
  `AbstractReactiveHealthIndicator.doHealthCheck`, `GatewayFilter.filter`, and `AttributeConverter` are not on the
  list (**Changed**): the servlet side of Spring Security can have a cache of users before the user service
  (`CachingUserDetailsService` and the `UserCache` of `AbstractUserDetailsAuthenticationProvider` keep a user by
  name, and the recorder does not see whether the cache is the one that keeps nothing), an RSocket requester asks
  `encodeValue` once for a connection, Spring Boot Actuator's `CachingOperationInvoker` caches reactive health
  responses when `management.endpoint.health.cache.time-to-live` is set without a row in `Operation`, the second-level
  cache of a JPA provider may keep what a converter made, and Spring Cloud Gateway is outside the jars that were read
  here. The reactive contracts of an authentication are on the list, because no class of Spring Security 7.1.3 and
  7.2.0 that asks them keeps the answer: `CachingUserDetailsService` asks only the servlet `UserDetailsService`.
  What a session keeps of a sign-in, and a cache that the project writes around a contract of the list, are known
  limits below;
- a method that a class of a library between the contract and the project declares again, for a contract of the list
  (**Changed**): `TypeBasedParameterResolver.resolveParameter` is still `ParameterResolver.resolveParameter`, and
  whoever asks through the contract asks each time (`aContractThatIsAskedEachTimeStaysOneBelowAClassOfTheLibrary`);
- the contracts that the project names itself (**New**), in `policy.perCallCallbacks`. The type of an entry is the
  library type that declares the method. An entry of a project names one type, and only the list of the recorder
  may speak for all types (**Changed**): `*.load` would otherwise take every method of that name out of the
  callbacks (`anEntryOfAProjectNamesOneType`). Section 9 has the form of an entry and how the engine binds the
  list to the baseline, section 10 how the plugin passes it. The recorder reads it from the system property
  `testgate.perCallCallbacks`, with commas between the entries, and trims and skips nothing: an entry that is not
  of that form, an empty one included, makes the recording uncertain and adds nothing
  (`aProjectAddsContractsThatAreAskedEachTime`, `entriesFollowTheSharedTableOfCases`).

Cost, which is precision only:

- An edit of code that makes something that is kept, including a constructor, is a full run, as for every bean of a boot.
- A test that makes a context and leaves it open when its class ends puts the making of it into the boot set. Close it.
- While a window of something that is kept is open, code that tests run on other threads is in the boot set too. A slow
  lazy bean that a background thread creates can therefore add methods that have nothing to do with it, and two
  recordings of such a suite may differ. That can only escalate more.
- An edit of a callback that is not on the list, or of anything that it calls, is a full run in a project whose test
  classes share a context. A callback that wraps much code puts all of it into the boot set: a `UserDetailsService`,
  an `AttributeConverter`.
- A callback that is not on the list and returns a publisher or a future that cannot be followed makes the recording
  of a project with a shared context uncertain, which is a full run each time (rule 6): a
  `ReactiveHealthIndicator`, a `GatewayFilter`. The reason names the callback. If
  its library asks each time and keeps nothing, the contract belongs into `policy.perCallCallbacks` (above). The
  same holds for a singleton that is itself a publisher or such a future, for
  example a `FluxMessageChannel`; there is no setting for that.
- A project with a context in a static field, or with an application that a test starts and leaves open, has every
  later test class as a context user, so the callbacks of all of them are in the boot set. The same holds for a bean
  factory or a context that a test makes for itself and does not destroy, also one in a local variable
  (`aBeanFactoryThatATestLeavesMakesTheLaterTestClassesItsUsers`). Nothing tells the recorder that such a container is
  gone. It could see that the garbage collector has taken it, but then the context users, and with them the boot set,
  would depend on when the collector runs, and two recordings of one suite could differ. So the container stays
  kept, and the recorder names the cost: when a test class ends and leaves such a container, it writes a line to the
  standard error stream that names the class (`aTestClassThatRunsWhileAKeptContainerLivesUsesIt`), after it has
  left the lock of the recorder (`theNoteAboutAContainerThatIsLeftIsWrittenWithoutTheLockOfTheRecorder`; the note
  about a shard that cannot be written does the same). Destroying the
  container in the test, for example with try-with-resources for a context, removes the cost.
- A lookup condition and a lookup key of a cached method run for every call and are in the boot set all the same,
  because the window of the cache aspect is one.
- A callback window that outlives its test class carries its opening test classes as a conservative union until the
  last overlapping callback window closes. If a plain test opens its own callback while an outliving callback from a
  context user is still open, hits of that overlapping callback also go to the boot set; once all open callback windows
  close, later callbacks in the plain test stay scoped again.
- What an object window records does not end with a container, so a context that a test makes and closes still puts
  the choices of its conversion service into the boot set.

Known limits:

- A library that keeps what a method of a JDK interface returned (`Supplier`, `Function`, `Callable`), or the result of
  a lambda, a method reference, or a closure that the project handed to it, where no row of the table observes it.
- A library that keeps what a method without a result did, where no row observes it. `Servlet.init`, `Filter.init`, and
  `ConstraintValidator.initialize` have rows.
- Test classes that share a library object in a static field, without a container that is kept and without a row of
  the table: their callbacks are not in the boot set. The same holds for a test class that reaches a context of the
  TestContext framework through a static field without loading it, where the test classes that load it do not use
  the callback.
- A class that is made at run time, and so has no class file in the project, and that gives an inherited method of
  the project to a library.
- A cache that the project writes by hand around a contract that is asked each time (**New**), of the list of the
  recorder or of the project: a wrapper that keeps what the object that it wraps answered, in a map or with
  `Mono.cache()`. A later test class gets the answer from the wrapper and never enters the method that made it, and a
  contract that is asked each time has no window that could put that method into the boot set
  (`aCacheThatTheProjectWritesAroundAContractThatIsAskedEachTimeIsNotSeen`: the second test class does not use the
  class behind the cache). What is left is the static graph (section 4), which follows the types that the code of
  the project names: `dispatch:` has no edge for a type of a library, so a wrapper that knows what it wraps only as
  the interface of the library does not lead there by itself. A cache through `@Cacheable` is seen, since
  `CACHED_METHOD` is a row of the table. Without the entry, the wrapper and what it wraps are callbacks, with the
  cost that is named above.
- What a session keeps of a sign-in (**New**). With a `WebSessionServerSecurityContextRepository`, which form login
  uses, Spring Security puts the `Authentication`, and with it the user that
  `ReactiveUserDetailsService.findByUsername` returned, into the `WebSession` of the client. A later test class gets
  it without a new sign-in only if it sends the session id of an earlier one, and that takes state that the test
  classes share: a cookie in a static field, a client bean that keeps cookies. The scan of the callers does not see
  it, because the answer is passed on to another class.
- A scope object that several bean factories share. Each bean factory counts on its own.
- A result that gets its value after its window has ended is followed only as a `CompletableFuture` of the JDK. Every
  other asynchronous result of the list of rule 6 makes the recording uncertain where its window is kept, which is a
  full run each time, and not a miss (including `CompletableFuture.completedStage`, whose `MinimalStage` is a
  `CompletionStage` and not a `Future`). Not seen: asynchronous types outside that list, including
  `io.vertx.core.Future`, `io.vavr.concurrent.Future`, `kotlinx.coroutines.channels.ReceiveChannel`, and Spring MVC
  `DeferredResult` and `WebAsyncTask` if returned by a kept bean or callback rather than a controller; a result that
  only holds a future or a publisher, in a field or in a collection; a method without a result that starts work on
  another thread; and a value that is lazy without being asynchronous, for example a `Supplier` that remembers. For all
  of these, what runs after the window has ended is credited to the test class that runs then, and not to the boot set.
- A `CompletableFuture` completion action (`whenComplete`, `thenApply`, or similar) that project or library code attached
  before the observed method returned runs after the recorder's own `whenComplete` callback has closed the window, so
  what it calls is credited to the test running at completion rather than to the boot set. This order cannot be changed
  because `CompletableFuture` runs completion actions last-in-first-out, and registering after the return is what keeps
  completion actions attached by the framework after the return inside the window.
- A future that never completes keeps its window open, so everything that runs after it is in the boot set. That can
  only escalate more.
- The reason of an uncertain cached result names the cached method only where the thread is inside of the cache
  aspect for it. A cache that asks for the value later, on another thread, has only the row.
- The body of a method that only evicts is not in the boot set. A test class that depends on an entry being gone is
  selected only through its own recording.
- Caches that an application switches on and that are not in the table: the cache of an actuator operation
  (`management.endpoint.*.cache.time-to-live`), whose method is found by its annotation, and the second-level and query
  caches of Hibernate.
- With `escalateOnBootSetTouch = false`, the users of an object that nothing sees end are only the test classes of
  its windows in which project code ran. A test class that reads such an object without a window is missing there. For
  a container that no load of the TestContext framework hands out, this limit is gone (**Changed**): every test class
  that runs while it lives is a user.
- Not tested: a Grails command object evaluates its `constraints` closure once and keeps the result in a static field.
  The closure is a class that the command class creates, so the graph leads from it to every test that uses the command
  class; no fixture shows that yet.

Examined without a row, for Spring Core, Beans, Context, Web, Web MVC, Cache, Data, Security, and Boot 4.1 and 4.2,
Jackson, Hibernate Validator, and Grails 8.1.1 and 9.0.0-M1:

| What | Why it needs no row |
|---|---|
| Return value handlers (the composite has no cache), message converters, handler interceptors, exception resolvers, locale and content negotiation strategies of Spring MVC | asked for every call, and no answer is kept. Their methods with a result are callbacks, apart from those of the list `EACH_TIME`. The media types of a message converter are kept by a resolver from its construction, inside the creation of a bean |
| `InstantiationAwareBeanPostProcessor`, `SmartInstantiationAwareBeanPostProcessor`, `DestructionAwareBeanPostProcessor`, and the pointcuts that an auto proxy creator asks, for a bean that is made for every caller | their methods return a value and are callbacks; what Spring keeps of the answers (`MERGED_DEFINITION` aside) is covered by that |
| The put and remove interceptors of JCache (`@CachePut`, `@CacheRemove`, `@CacheRemoveAll`) | the value is an argument of the caller; key generators and cache resolvers are callbacks |
| Group sequence providers and the `ParameterNameProvider` of Hibernate Validator | the first is asked for every validation, the second is a callback |
| Handler mappings, the lookups of `@ControllerAdvice`, `@InitBinder`, and `@ExceptionHandler` methods, session attribute handlers | filled at boot or from reflection alone; the beans come from the bean factory (`SINGLETON`) |
| View resolver caches, the template caches of Thymeleaf and of GSP (`pageCache`, `templateCache`), layout and page locators, message sources, resource resolvers | keep what was read from files, and the rules for files and views decide about those |
| Reflection, annotation, and type caches of Spring Core, `SpringFactoriesLoader`, merged bean definitions (their post processors have the row `MERGED_DEFINITION`), injection metadata, the transaction and cache attribute sources, the metadata of Hibernate Validator and of Spring Data, the introspection of Jackson | content from class files and annotations alone, and a change there is a change of shape |
| SpEL expressions (`@Value`, conditions of listeners, method security) | the parsed text is kept. `@Value` is evaluated inside the creation of its bean, the others for every call. The expressions of the cache annotations are not of this kind (**Changed**): Spring evaluates the condition and the key of a lookup for every call, but `unless` and the key of a write only when it writes, so the rows of the cache aspect contain them |
| Repositories and their fragments, converters, and callbacks of Spring Data | beans (`SINGLETON`, `OBJECT`), `CONVERTER`, or asked for every call |
| Filter chains, authentication managers, and authorization of Spring Security | built at boot or by the bean factory, and asked for every request |
| Binding of configuration properties, endpoint discovery, and error pages of Spring Boot | inside the creation of beans, or at boot |
| Tag library lookup and tag invocation, codecs, data binding converters (`conversionHelpers`), binding include lists, the link generator cache, artefact, renderer, and mime type lookups of Grails | registered at boot, when the beans are in the boot set, or asked for every call |

`uncertain` is called if a `TestContextManager` was created and its delegate was not found, or the class that declares the
delegate's `loadContext` was not observed, if the class that declares `restart()` or `pause()` of a loaded context was not
observed, if `getBeanFactory()` of a loaded context is not declared by Spring, or a class that declares one of the
methods of the container rows of its bean factory was not observed, if a class that a row names lacks a method for one
of the names of the row or a required call inside of one, if a context that no observed load has made came from the
context cache, if a context was loaded although
the context cache gave no answer to a delegate that asks it, if a window ends that never began, if a class whose
observed method names a type of Spring cannot call the recorder, if a window that belongs to the boot set returned an
asynchronous result that cannot be followed (rule 6), if a class file of the project or an entry of
`testgate.perCallCallbacks` cannot be read, if a
class that was loaded before the agent could not be observed afterwards (section 7), and in Spring AOT mode. "Observed"
means the class of
this name and this class loader, so another delegate says nothing about the one in use. Hidden classes cannot be
observed. A method that only has the name of an observed one, with other parameters, is neither observed nor required.

While a context boots, hits of other threads go to the boot set and not to a test. That can only escalate more.

### Pages (GSP)

Verified on Grails 8.0.2, 8.1.1, and 9.0.0-M1: test JVMs compile pages from source at run time, even if precompiled classes are
on the class path. The class name is the absolute path of the file without one leading `/` and with every `[^\w\d]` replaced
by `_`; the code source is `file:/groovy/script`.

- Recorder: instruments these classes (`*_gsp` and their nested classes with that code source), not only `gsp_*`.
- Merger: translates each such name to the precompiled class of the declared `.gsp` file (edge kind `gsp-class`), so that a baseline
  contains no machine paths. A page class that matches no declared file fails the merge, except inline test templates
  (`test_<millis>`).
- Selector: a page class (source of a `gsp-class` edge) is judged only through its file and the boot view rule. Rules 1 to 6 of
  section 6 do not apply to it, nor do its digests. The boot view rule needs a boot method of the page itself (section 6). The walk crosses `gsp-class` edges in both directions.
- `route:grails-artefacts -> class:X`, kind `name`, marks artefacts that Grails finds by convention: an added or deleted `X` is
  `DISCOVERABLE_CLASS` even if other classes refer to it.
- Digests: drop the field `SOURCE_CHECKSUM` of pages. Classic Groovy call sites (Grails 8.x application classes): ignore
  `$createCallSiteArray*`, `$getCallSiteArray`, and `$callSiteArray`, and digest the name of a call site instead of its index, so
  that one added call does not change every method.
- Plugin: recording and graph need `compileGroovyPages`, and `build/gsp-classes/main` belongs to `mainClassDirs`.

## 7. Recorder (`test-gate-runtime`, package `com.triumphinteractive.testgate.runtime`)

**No JaCoCo (Changed).** Two properties of JaCoCo contradict "fail closed". A method left by an exception from a callee
before its first probe leaves no hit, so `int read() { return Integer.parseInt("bad"); }` looks as if it never ran. And
`getExecutionData(true)` copies and then clears live arrays, so a hit from another thread in between is lost. We need
neither lines nor branches, only "was this method entered", so the recorder is an own small Java agent:

- `test-gate-runtime` is one jar: class path entry and `-javaagent` at once (the agent jar is on the system class path, so
  there is one copy of the classes). It contains a relocated ASM and no other dependency.
- The transformer inserts one static call at the entry of every method with code, including `<clinit>`, constructors, and
  synthetic methods. It adds no member, so reflection, Spring, and serialization see unchanged classes, and it coexists with
  the `jacoco` plugin. A callback (section 6) gets more static calls: one before the hit, one at every return, which gets
  a copy of the result and the name of the method if the result is an object, and one in a handler for every exception,
  which throws the exception again.
- Classes that were loaded before the agent started (**Changed**), for example by another agent that is named earlier
  on the command line, did not go through the transformers. At its start the agent therefore asks the JVM for all
  loaded classes. A project class among them makes the recording uncertain, because its entries were not counted.
  Every other class that the JVM says it can change is retransformed, so that a class with a row of the table gets
  its calls; the classes of the bootstrap loader and of the recorder itself are left out. A class that does not reach
  the transformer of the rows, or that the JVM refuses, makes the recording uncertain (`TestGateAgentTest`,
  `anOperationOfAClassThatAnEarlierAgentLoadedIsObserved`).
- Only project classes are instrumented: a class with the name of a project class file, or a page compiled at run time. A
  project class that cannot be instrumented, or whose loader cannot see the recorder, calls `uncertain`.
- The bytes that the JVM defines must be those of a class file. Nothing else counts, neither the code source nor what the class
  loader returns as a resource. The same steps in another encoding are the same code. One difference is accepted: the probes
  of JaCoCo.
  Their members and instructions must be literally those that JaCoCo writes, and every other step of the code must be the same,
  apart from the moved jumps and local variables. No instruction is accepted because it seems to have no effect. Tested with
  the agents 0.8.13 and 0.8.16, and with the instrumentation of 0.8.16 on libraries, including interfaces from before Java 8.
  Another version of JaCoCo that writes something else makes the recording uncertain.
  Everything else calls `uncertain`, also load-time weaving and other agents that change project classes before the recorder.
  Inline mocks of Mockito change classes after it and need no exception (tested with 5.23.0).
- Segments are switched by swapping the hit array, never by clearing it. Old arrays are read again before the shard is
  written, so a late write of another thread is credited to the segment that it began in. No hit is lost.
  A segment that runs again gets its own array back (**Changed**), so a window allocates nothing: in
  `windowsCostNoMemory` of `RecorderStateTest`, 1000 windows with 20,000 registered methods allocate less than 2 MB on
  the thread that switches. With a new array for each switch it was 49 MB (the same loop at revision `617f0d6` with the
  old allocation, JDK 21 on Windows, `ThreadMXBean.getCurrentThreadAllocatedBytes`, one run).
- A window costs at most two switches of the segment, at its start and at its end. Nothing is switched by a callback inside of
  another callback of its thread, by `doGetBean` for a singleton or a prototype, by `getArgumentResolver` for a parameter
  that Spring knows, by a conversion that knows its printer or parser, and by the cache aspect for a method without a
  result to keep: these only note the call for their thread.
- The window of a callback or of an object that nothing sees end creates no object (**Changed**): the open windows of
  these two kinds are counters, and the segment of a set of open windows is looked up in an array. In
  `aCallbackWindowAllocatesNothing` of `RecorderStateTest`, 100,000 rounds of three such windows allocate less than
  100,000 bytes on their thread; at revision `5116a82` the same loop allocated 241,600,000 bytes (JDK 21 on Windows,
  `ThreadMXBean.getCurrentThreadAllocatedBytes`, one run). That holds outside of a test class too (**Changed**):
  in `aCallbackWindowOutsideOfATestClassAllocatesNothing`, 100,000 callback windows before the first test class,
  100,000 while a context boots, and 100,000 between two test classes allocate less than 100,000 bytes each; at
  revision `4b5079f` they allocated 41,600,000, 41,600,000, and 82,400,000 bytes (same method, one run).
- `ContextLoadTransformer` and `ContextLoads` report the boots of Spring contexts and the keep windows (section 6), for the
  rows of `Operation`. They use reflection and names, so that the jar has no dependency on a framework. Each call that
  the transformer adds passes the row and the method that it is in as a text, for the reasons of an uncertain
  recording. Statistics are observed facts: contexts returned by a load, returned again for the same configuration
  object, and closed during a load.

```java
public final class TestGateRecorder {
    public static TestGateRecorder current();      // a no-op instance unless recording is enabled
    public boolean enabled();
    public void testStarted(String testClass);     // top-level class; nested calls for the same class are counted
    public void testFinished(String testClass);
    public void bootStarted(String contextId);     // ends the running segment first
    public void bootFinished(String contextId);    // the window goes to the boot set; also call it after a failed boot
    public void containerStarted(String container);   // before its first keep window
    public void containerStarted(String container, boolean handedOut); // true: part of a context that a load hands out
    public void containerDestroyed(String container); // before a test class ended: it served that class only
    public void containerFollows(String container, String other); // shares the fate of the other one; null: kept
    public void keepStarted(String container);     // a window that also stays with the running test classes
    public void keepFinished(String container);
    public void contextBooted();                   // stats only: a real boot, not a window around a restart
    public void contextRebooted();                 // stats only: that boot was not the first of its configuration object
    public void contextEvicted();                  // stats only
    public void contextUsed();                     // marks the running test class, or both neighbors of a gap
    public void uncertain(String reason);          // the recording cannot become a baseline
    public void uncertainIfKept(String reason);    // the same, but only if what runs now belongs to the boot set
}
```

`uncertainIfKept` attaches the reason to the segment that gets the hits at that moment. The shard lists the reason if
that segment counts for the boot set when the shard is written: a boot, an object window, a container that is kept or
undecided, a callback of a context user, or what ran before the first test class. Segments that become one keep the
reasons of both (`aDoubtCountsOnlyWhereItsWindowBelongsToTheBootSet`, `aDoubtStaysWhenSegmentsBecomeOne`).

Two container names are reserved: `kept` for an object that nothing sees end, whose windows are always in the boot set,
and `callbacks`, whose windows are in the boot set if a test class of the window is a context user at the end.

Ownership is per top-level test class; `@BeforeAll`, `setupSpec`, `cleanupSpec`, and `@AfterAll` belong to it. A JUnit
Platform `TestExecutionListener` drives it for Jupiter and Spock alike. One case needs a Spock global
extension (`TestGateSpockExtension`, **Changed**): Spock runs the initializers of `@Shared` fields before it reports the start of
the specification. Without the extension, those of the first specification in a JVM go to the boot set. The tests
`initializersOfSharedFieldsBelongToTheSpecificationOnly` and `spockLifecycleBelongsToTheSpecification` of `EndToEndTest` fail
without it. The extension does nothing else.

Hits between two test classes go to both neighbors, or to the boot set if there is no preceding test. Overlapping test
classes (parallel execution in one JVM) call `uncertain`.

System properties set by the plugin: `testgate.record=true`, `testgate.shards=<dir>`, `testgate.task=<task path>`,
`testgate.classes=<text file with one absolute project class directory per line>`.

Shard `worker-<pid>-<seq>.json` (canonical JSON, written at the end of the test plan and on JVM shutdown, atomically):

```json
{
  "schemaVersion": 1,
  "task": ":test",
  "complete": true,
  "uncertain": [],
  "classes": {"com/example/A": "<sha256 of the original class bytes>"},
  "boot":    {"com/example/A": ["<init>()V"]},
  "initialized": ["com/example/A"],
  "tests":   {"com.example.ASpec": ["com/example/A"]},
  "contextTests": ["com.example.ASpec"],
  "stats": {"boots": 1, "evictions": 0, "reboots": 0, "gapFlushes": 0, "millis": 1234}
}
```

After the last test plan has ended with nothing open, the shutdown of the JVM writes nothing more (**Changed**). Spring
closes its contexts in a shutdown hook, and what that does would otherwise mark the last test class as a context user
by chance (`whatHappensAfterTheLastPlanIsNotRecorded`).

`initialized` lists classes whose `<clinit>` ran. A class with two digests in one run or a digest that differs from the class
file (except pages compiled at run time), a missing shard, `complete: false`, or a nonempty `uncertain` fails the merge.

The merger (`core.coverage.CoverageMerger`) builds the inventory from JUnit XML and requires, per task, that every executed test class
is in a shard and that every test class of a shard has a report. Changes to the model: `CoverageBaseline` gets `SortedSet<String> initialized`; `TestCounts` gets
`SortedMap<String, SortedMap<String, Integer>> methods`, the number of executed invocations by reported class and by test name, and
`skippedMethods` with the same form, for example `{"p.ATest": {"a()": 1}, "p.ATest$Inner": {"a()": 1}}`. The class is a member of
its own, also in JSON, because a display name can contain any text.
Names are kept as they are, invocation indexes included, except that an identity hash code after a qualified class name or an
array type becomes `#` (`p.Row@1fa3c`). It has 5 to 8 hexadecimal digits without a leading zero, and the end of the name, a blank,
`,`, `]`, `)`, or `}` follows. Indexes are stable, because the test verifiers accept only appended rows as an addition.
The run check compares both maps, so that neither a new test nor a skip can stand in for a missing
old one. Test names with other volatile parts, such as a time or the hash code of a class without a package, fail the check.

Hash codes with fewer than 5 digits are kept on purpose: `lib.core@12` and `lib.core@13` can be labels, and a skip could
move between them unnoticed. On HotSpot (31 random bits) one printed object in 32768 has such a hash code. The check of an
unchanged test then fails with `FEWER_TESTS` (or `NEW_SKIP`). If it came up in the checked run, a rerun fixes it; if it is in the baseline, a new
recording does. A test avoids both with a display name or a `toString()`.

Invocations with equal names share a count, so between two rows of one class that differ only in their hash codes, a skip can move.

Known limits, to be documented: work of one test that still runs in the background during a later test is credited to the
later test, and mutable state that tests share within a JVM is visible only through the rules above.

## 8. Selection

Order of checks, all collected (do not stop at the first), decision `FULL` if there is any escalation:

| Code | When |
|---|---|
| `KILLSWITCH_ACTIVE` | the kill-switch file exists, also if it cannot be parsed |
| `BASELINE_MISSING`, `BASELINE_INVALID`, `BASELINE_UNSEALED`, `BASELINE_COMMIT_UNAVAILABLE`, `TOOLCHAIN_MISMATCH` | section 5 |
| `POLICY_PATH` | a changed path (old or new name) matches a rule |
| `UNMAPPED_FILE` | not ignored, no class of base or head comes from it, and no contributor declared it |
| `UNANALYZABLE_FILE` | a contributor or scanner gave up on it |
| `TEST_WEAKENED` | an existing test source changed in a way that is not append-only, was deleted, or was renamed |
| `BOOT_METHOD_CHANGED`, `BOOT_SHAPE_CHANGED`, `FRAMEWORK_CLASS_CHANGED`, `BOOT_VIEW_CHANGED`, `DISCOVERABLE_CLASS`, `INITIALIZER_CHANGED` | section 6 |
| `MODULE_CHANGED` | a `module-info` class was added, was deleted, or has a different digest |
| `NEW_TEST_TASK` | a test task has no inventory in the baseline |
| `TEST_TASK_MISSING` | the baseline has results of a test task that does not take part any more |
| `TEST_DISCOVERY_CHANGED` | `discovery` of a test task differs from the baseline, or a test class of both, or a class nested in one, is now left out or no longer left out |
| `TEST_CLASSPATH_CHANGED` | a file on the class path of a test task that the project does not build has another content, name, or position |
| `UNMAPPED_TEST` | the baseline has results of a test that is not a class of base or head, so nothing can select it |
| `FORCED`, `SHADOW_MODE` | requested; does not affect `naturalDecision`, and neither does `KILLSWITCH_ACTIVE` |

Changed classes are those whose digest differs between base and head, plus added and deleted ones. A changed source file
whose classes all have equal digests (comments, formatting) affects nothing. A changed GSP file escalates as
`BOOT_VIEW_CHANGED` only if its page ran at boot, or if there is no evidence about that (section 6); its tests are selected as usual. Selected tests: backwards closure over base
edges, head edges, and `test -> class` edges from coverage; plus changed and added tests; plus tests of the head graph that
are not in the baseline inventory; plus canaries. Deleted tests are not selected. A canary that does not exist is an error.

**Append-only edits.** An existing test source may gain tests, nested test classes, comments, single imports of names it does not
use, and literal rows at the end of the only table of a Spock feature. Everything else is `TEST_WEAKENED`. The rules
depend on what an annotation or superclass means. Names are resolved in this order: types of the file, single imports, classes of the
same package in the base or head graph, imports on demand. A name that any class of the project declares for a member
class, a name that belongs to a project class, and in Groovy a name that another import on demand of a library or
module could bring, stay unknown and escalate. A new feature, quoted or not, and a new row need a proven
specification, because an ordinary method can override an inherited one: the class has Spock's `@SpecMetadata` in the head
graph (this covers base classes of the project and of libraries), or, without a compiled class, it extends `spock.lang.Specification`
itself. A new JUnit test in a Java class with a superclass or interface needs a proof from the base and head graphs: all
supertypes, at any depth, are project classes or `java.lang.Object`, are in both graphs with an equal shape, and
have no method with the name of the test, whatever its signature or visibility. Every other supertype of a library, the JDK, or Groovy
escalates, and so does every new JUnit test in a Groovy class with a superclass or interface. A new JUnit test or nested class
also escalates if its class is abstract or has a subclass in either graph, and a nested class if a project supertype declares a
member class with its name. A fixed order of methods or classes counts for the class and all enclosing classes, also
if a project supertype or an annotation of the project brings it.
Known limits: a `native` method of a project supertype and an order that a library class or a composed annotation of a library brings
are not visible; a base class that looks up test methods by reflection can see a new test;
a **library** class in a package of the project, or a member class inherited from a library, is not visible and could hide an
imported name. The verifier checks only edited files, so it does not report a new class that hides a
name in an unedited test.

Ignored files by default: `**/*.md`, `**/*.adoc`, `LICENSE`, `NOTICE`, `.gitignore`, `.gitattributes`, `.editorconfig`, unless
they are below a source or resource directory of the project. `sourceReadingTests` are evaluated before that, and so
are edges of kind `reads`: the scanner adds `class:T -> file:<path>` if a test class has a string constant that ends with the
name of an ignored kind of file (`README.md`, `LICENSE`) for each such file in the repository. Default core rules: Gradle files, `gradle/**`, `buildSrc/**`,
`build-logic/**`, lock files, `gradle.properties`, `**/META-INF/**`, and `.test-gate/**`. Exactly the configured baseline files, kill-switch, and
audit log paths are exempt from every rule, tracked or not; a similar name is not enough.

`sourceReadingTests`: test class to globs; a changed path that matches selects the test, in addition to everything else.

**Shadow check (Changed).** The kill-switch trips when a complete run has a failing test outside `wouldSelect` and
`naturalDecision` is `SCOPED`. If the selector itself said `FULL`, it did not miss anything.

## 9. Engine command line

`Main <command> --request <file.json>`; exit code 0 success, 2 gate failed (reasons on stderr), 3 usage or internal error.
The plugin treats every code except 0 as a failure of the gate. Every request has
`"schemaVersion": 1` and, except `clear-killswitch`, `"project"`: the fields of `ProjectLayout` with string paths. Absent
optional inputs are `null`. All members are required.

| Command | Further request members | Writes |
|---|---|---|
| `graph` | `gateFiles` [paths], `output` | `graph.json` |
| `plan` | `mode` (`preflight`, `shadow`, `authoritative`), `forceFull`, `baseRef`, `headGraph`, `baseline` {`coverage`, `graph`, `receipt`, `requireSealed`}, `otherGateFiles` [paths], `toolchain` {string map}, `testTasks` {task: {`discovery` {string map}, `excluded` [classes], `classpath` ["name digest"]}}, `policy` {`alwaysFullRun` [globs], `disabledRules` [ids], `ignored` [globs], `escalateOnBootSetTouch`, `enforceAppendOnlyTestEdits`, `canaries` [classes], `sourceReadingTests` {class: [globs]}}, `killSwitch`, `auditLog`, `output` | `selection.json`, summary on stdout |
| `merge` | `headGraph`, `gateFiles` [paths], `shards` (directory), `junitXml` {task: directory}, `recordingId`, `executions` {task: file}, `testTasks` as in `plan`, `toolchain`, `outputCoverage`, `outputGraph`, `outputReceipt` | the baseline |
| `verify` | `selection`, `headGraph`, `baselineCoverage`, `junitXml` {task: directory}, `executions` {task: file}, `toolchain`, `killSwitch`, `auditLog`, `otherGateFiles` [paths], `tripOnMissedFailure`, `infrastructureFailures` [classes], `output` | `receipt.json` (type `RUN`), maybe the kill-switch |
| `explain` | `headGraph`, `baseline`, `file`, `test` | explanation on stdout |
| `clear-killswitch` | `killSwitch`, `reason`, `auditLog` | removes the switch, appends to the audit log |

`gateFiles` are the configured baseline coverage, graph, and receipt, the kill-switch, and its audit log, of all projects of the
build that have a gate. Exactly these files do not make the working tree dirty; the engine knows no default paths.
`otherGateFiles` are those of the other projects. They are no change of this one.

`merge` compares the execution markers with `recordingId`, so that a skipped task cannot stand for an empty one. The
setups in `testTasks` are those from before the first test task ran.

`selection.json` contains the content digest of every changed file (`null` if deleted) and the SHA-256 of `headGraph`, and a
unique `planId`. `verify` recomputes them and fails on any difference: a receipt must describe the sources that were tested.
It also needs one execution marker per `Test` task with selected tests (`"executions": {task: file}` in the request; the file
holds the `planId`), so that reports of an earlier run cannot be used. The receipt names the digest of the change set.

`failClosed` from the README DSL does not exist (**Changed**): there is no way to turn it off.

## 10. Gradle behavior

- Activation: `testGateVerify` in the task graph turns the gate on for all participating `Test` tasks; a plain `test` run is
  unaffected. `-PtestGateCollect=true` turns recording on. Both decisions happen at configuration time.
- While active, `Test` tasks run after `testGatePlan` (`testGateVerify` depends on both), read `selection.json` in a `doFirst`, are skipped if nothing is selected
  for them, write their execution marker in a `doLast`, do not fail the build on their own (`testGateVerify` does), and are never up to date or from the cache.
- `testGatePlan` and the start of a recording delete shards, markers, and `TEST-*.xml` of all participating tasks, also of
  tasks that are then excluded (`-x`), and no other file: the report directory can belong to something else, too.
- Every task that writes into a class or resource directory of the project must do its work. `testGateGraph` fails if a
  condition (`onlyIf`, `enabled = false`) skipped one, because old class files hide every change. Executed, up to date, from the
  build cache, and without source are fine. A condition that we add last tells the difference, also with the configuration
  cache. A compiler with `failOnError = false` and a writer that `classes` does not depend on fail the build.
  Known limits: a task that writes there without declaring it as an output, an action that ends its task with
  `StopExecutionException`, and a condition that another `whenReady` hook adds after ours are not detected.
- A test task fails if its filters, options, candidate classes, or the content of its libraries differ after its tests from
  what the engine was told, for example because of a `doFirst`. It then writes no marker, so there is no receipt and no
  baseline. An action of a task that the plan skips does not run, so it is not seen.
- A `--tests` option on a participating task fails the build while the gate or the recording is active.
- While recording: our agent is added, `forkEvery` and `maxParallelForks` stay as the user set them, same rules for
  up-to-date and cache. A test task that a condition skips fails the recording.
- `-x` on a task that the plan or the recording needs, such as `compileJava`, fails the build. An excluded `Test` task is left
  to `testGateVerify`, but fails a recording.
- `testGateVerify` and `-PtestGateCollect=true` in one build fail, and so does `testGateMergeCoverage` without the property.
- A `JvmTestSuite` gets the project as a jar. While recording, the class path has the class directories in the place of the jar,
  because the recorder knows project classes by directory. The order stays, and the recorder is the last entry. Any other archive that the project builds itself fails the recording.
- `testGateTools` and `testGateRuntime` are resolved through detached configurations, so that plugins which align versions in
  all configurations cannot change them.
- Only the JUnit Platform is supported. `testDefinitionDirs`, `dryRun`, and a shared report directory fail the build.
- Production configurations and archives are identical with and without the plugin.
- One project per gate. Changes in other Gradle projects of the repository are unmapped and escalate. A changed jar of an
  included build outside of the repository is `TEST_CLASSPATH_CHANGED`. Gate files of an included build count as changes.

## 11. Conventions for this repository

- **Languages: what we ship is Java, Groovy, and Gradle (Groovy DSL) only.** That covers the published modules, their tests,
  the fixtures, the proof harness, and the build logic. Documentation, the website, and repository tooling are outside this rule
  and use the same setup as Triumph Reload (Antora, the Node based site generator, its check scripts).
  Projects that use the plugin may contain Kotlin: its classes map to `.kt` files like those of any JVM language, and edits to
  Kotlin tests escalate. We test that without Kotlin code, with generated classes.
- No em or en dashes anywhere. Published code is Java. Four spaces. Comments only where the code cannot say it.
- Tests assert behavior with real inputs (compiled classes, real Git repositories), not mocks of our own types.
- `test-gate-fixtures/` holds standalone builds that resolve the plugins from a local Maven repository in
  `build/test-maven-repo`; they are never part of the root build's class path.
- Text files LF, JSON canonical, paths with forward slashes and relative to the repository root.
- Never claim more than what a test in this repository proves.
