# Module contracts and design decisions

This file refines `ARCHITECTURE.md`. Where the two differ, this file wins; each difference is marked **Changed**.
Java types in `test-gate-core` (`core.graph`, `core.coverage`, `core.selection`, `core.policy`, `core.verify`) are the
other half of the contract.

## 1. Targets (**Changed**)

One release line targets both lanes. Published modules compile for Java 21 and against the lower lane.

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
  **Changed.** The impact walk omits a caller's edge to a dispatch node with no outgoing edge in either graph.
  Both graphs count because a caller can disappear in the same edit that adds an implementation.
  A private, final, non-static member of a confirmed final Jupiter test can omit the subtype edge from dispatch
  to the member itself. The scanner requires a plain unannotated subclass with a plain constructor chain to Object,
  no other users or names, and direct construction followed immediately by a call in a test method. The method
  must be defined on the member and cannot use its receiver. The test still reaches its member and the member
  still depends on its superclass. Static helpers, configurations, interface implementations, lambdas, factories
  and uncertain cases keep their edges. This rule does not establish confinement for arbitrary reflective code.
- `name` edges: a string constant or annotation value that equals the binary or internal name of a project class.
- **Class readers (Changed).** A class that uses a library whose purpose is to read class files, or to list the classes of a
  package, has the edge `class:X -> route:project-classes` of kind `scans`. The node counts as changed whenever a class
  that is not a precompiled page changed, was added, or was deleted, **and whenever a source file of such a class
  changed, even if all of its classes have the same digests** (formatting, comments): the digests leave out line numbers
  and other debug information, which a reader of the class file still sees. So an architecture test runs for every such
  change although it refers to no class. Tested with a test that reads the class files with ASM and is run for real: it
  fails after a blank line, a new method, a new class, and a deleted class, and the plan contains it each time. The
  libraries, by the beginning of the internal name: ArchUnit (`com/tngtech/archunit/`),
  jMolecules (`org/jmolecules/archunit/`), Taikai (`com/enofex/taikai/`), Spring Modulith (`org/springframework/modulith/`
  with `core/`, `docs/`, and `test/`, not the annotations of the modules), ClassGraph (`io/github/classgraph/`), Reflections
  (`org/reflections/`), Guava `com/google/common/reflect/ClassPath`, Spring `ClassPathScanningCandidateComponentProvider`,
  `ClassPathBeanDefinitionScanner`, and `org/springframework/core/type/classreading/`, the `ClassReader` of ASM and of
  Spring's copy, BCEL (`org/apache/bcel/`), Javassist (`javassist/`), JDepend (`jdepend/`), Jandex (`org/jboss/jandex/`),
  the class file API of the JDK (`java/lang/classfile/`), and OpenPojo (`com/openpojo/`). The use counts in every source
  set, as a typed reference, an annotation, or a supertype. Tested with stand-ins of these names and with the real ASM
  reader. The Spring Boot fixture proves two of them with the real library in both lanes: ArchUnit (`LayerRulesTest`,
  mutant `pricing-reaches-into-orders`) and Spring's `ClassPathScanningCandidateComponentProvider` (`FinalClassesTest`,
  mutant `price-tag-can-be-extended`). Each mutant breaks only that test, which refers to no class of the application.
  The other libraries of the list are not tested with the real library.
  Three more uses count, each narrower than a type, so that ordinary tests are not marked:
  a call of a method `forPackage*` of EqualsVerifier (`nl/jqno/equalsverifier/`), a call of `findAllClassesIn*` or
  `streamAllClassesIn*` of `ReflectionSupport` or `ReflectionUtils` of the JUnit Platform, and any use of Spring's
  `PathMatchingResourcePatternResolver` in a class of a test source set. Production code mostly uses that resolver for
  other resources and at boot, where the edge would turn every changed class into `BOOT_READS_CLASSES`. In a test source
  set it does not count either if each use is `new PathMatchingResourcePatternResolver().getResources("...")` with a constant
  path that ends in a type of file without classes, such as `.properties` or `.xml`, and nothing else in the class names the
  resolver (**Changed**, `ResourcePatterns`). A call is every
  way in which bytecode names the method with its owner (**Changed**): an invocation, a method reference
  (`ReflectionSupport::findAllClassesInPackage`), a method handle as a constant, and the bootstrap method of a dynamic
  call or constant with its arguments. A name without an owner counts if the class also names the type: a string
  constant (reflection with `getMethod("forPackage", ...)`), a dynamic call of Groovy, a method pointer or method
  reference of Groovy, and an entry of a call site table of Groovy. The class names a type with a typed reference or
  with a string constant that is as a whole its name (**Changed**: only a typed reference counted here, so
  `Class.forName("...ReflectionSupport").getMethod("findAllClassesInPackage", ...)` was not seen): there is one set
  of named types for all rules. A type of the lists also counts if the class only
  names it in a string (**Changed**, `Class.forName("com.tngtech.archunit.core.importer.ClassFileImporter")`): a string
  constant that is as a whole a class name, with dots or slashes, and begins with an entry of the list. A sentence
  that contains such a name does not count, and neither does a name that the code puts together at run time. These
  uses are tested with stand-ins and with the real `ReflectionSupport`.
  Known limits: `ApplicationContext.getResources` and other resolvers with a pattern for class files, the resolver in
  production code, a Groovy class compiled with call site arrays instead of `invokedynamic`, code of the project that lists
  class files itself, and a library that scans on behalf of its caller are not seen. `sourceReadingTests` covers such a test.
  The node stands for class files only: a reader that lists resources is not selected for a changed resource, and a
  precompiled page or its GSP file does not count. A class whose bytes differ for another reason than its source file
  (another compiler, a generator with an input outside of the source directories) counts only if its digests differ.
- Digests in `ClassInfo` ignore debug information, so that formatting and comments select nothing. Apart from the
  class readers above, one thing can still see it, and this is a known limit: a test that asserts on the line numbers
  of another class, for example in a stack trace or in a log pattern with the line, is not selected when only the
  formatting of that class changed. Normalize known build timestamps of precompiled GSPs,
  but only in a class that is positively identified as a generated page (superclass and generated members, not the name), and
  only the timestamp field and the instruction that initializes it.
- A supertype or interface outside the project whose bytecode the scanner cannot read may contribute inherited tests, so a
  concrete class of a test source set that has one counts as a test.
- **Graph format (Changed).** Only `graph.json` uses compact UTF-8 JSON with a final LF. Its `schemaVersion` is 5 (**Changed**: `memberDigest` of each class, section 8).
  Earlier versions require a new baseline. The keys in every object and the strings in every array are in increasing
  UTF-16 order, without duplicates. After `schemaVersion` and `sourcesDigest`, `structure` holds the graph.
  `structure.calledNames` has the names of the calls that the private helpers below need.
  A method body digest that occurs once is a string. Repeated digests are stored once in `structure.bodies` and
  referred to by zero-based integer index. Both forms preserve the complete digest of each method.
  Edges are grouped by source and kind. The kind `+` stores matching `type` and `dispatch` lists once, with
  their `class:` targets. Reading restores both edges. Literal kinds beginning with `+` get an extra leading `+`.
- `graph.json` stores `sourcesDigest`: SHA-256 over the sorted paths and content digests of all files below the source and
  resource directories. `plan` recomputes it for the head graph and exits with 3 if it differs, because the classes
  were then not compiled from these sources. An edit in the moments between compilation and `graph` is not detected.
  If files cannot be read, the command fails with the first of them by path, after every read has ended, so the
  message does not depend on timing. That is the graph of a build. The committed graph of a baseline has the digest
  of the entries `sourceFiles` of its `coverage.json` instead (**Changed**), which a key protects (section 5): the
  plain digest of all files would let somebody test a guess about a local file with few possible contents.
- **Private helpers (New):** a private method with a body and without annotations is no part of the shape, only of the
  method digests, with its flags, signature, and exceptions (`ClassDigests.isHelper`). A new one, a deleted one, and another
  signature count as a change of the bodies that call it. Methods that something finds by their names stay in the shape:
  accessors (a getter only without parameters: a private `isLetter(char)` is no property), conversions, operators, `call`, `main`, and the hooks of serialization, of the lifecycle of beans and domain
  classes, and of Groovy for missing members. A dynamic call of Groovy finds private methods of other classes too. So
  the change counts as one of the shape if a method or field with that name is in the class on both sides or in a class of
  the project above or below it, or if `calledNames` of one of the two graphs has the name (`Relatives`). That list has
  every name that Groovy code of the project calls dynamically on an object other than itself, or on itself if no
  class of the same source declares such a method (`DynamicCalls`). If one does, a closure may still pass the call on to
  its delegate, so the name is there as `p/Source#name`, and counts for the classes of all other sources. The names in
  `default-init-method` and `default-destroy-method` of XML files in the resources are there too. A name that only exists as a text while the code
  runs is not found. The rules for edits of tests also compare the names and descriptors of these methods
  (`TestFamily.sameShapes`).
- **Constants (Changed):** no source heuristic. A changed constant is part of the shape digest of its class, and every
  class that inlined it has a different body digest in the head graph. The selector compares *all* class digests of base
  and head, so inlined constants are found exactly.
- `DependencyGraph.tests` lists classes that contain tests (JUnit Platform annotations, also inherited and composed, or
  `spock.lang.Specification` subclasses), not helpers or abstract bases. Nested test classes count as their top-level class;
  one that test classes inherit from a base class counts for the test class that ran it (section 9, test owners).
  Discovery records `test` edges to every container it visits, including inherited `@Nested` classes, even after a
  definite test was found. The test family includes these containers, project supertypes, interfaces, nested classes
  and annotations, transitively. An exclusion can change for any of their class files. Class output directories
  are followed through links in the graph and when checking which tasks needed to record, even without source files.
- `graph.json` also stores the files that contributors declared, and with reasons the unanalyzable files and those with
  unknown users (`unknownUsers`). A change to a file of the last two groups escalates. An unanalyzable file may have any
  dependency, so whatever changes is treated as a change to it. The dependencies of a file with unknown users are complete,
  for example a template that nothing names, so another change matters only through its edges.
- An edge kind `<kind>@<method name and descriptor>` belongs to one method of the source class. The boot walk ignores the edge
  if the recorder did not see that method in a boot window. The Spring Boot adapter uses it for a class that computes the
  name of a template and thus depends on all of them.
- **Template engines of the Spring Boot adapter.** Thymeleaf (`spring.thymeleaf.prefix`, files `.html`), FreeMarker
  (`spring.freemarker.templateloaderpath` and `prefix`, files `.ftlh` and `.ftl`), and Mustache (`spring.mustache.prefix`,
  files `.mustache`). The settings come from `application*` and `bootstrap*` files (`.properties`, `.yml`, `.yaml`) in the
  resource directories and their `config` directories; a setting that cannot be read statically makes the templates of
  that engine unanalyzable. Edges between templates: Thymeleaf fragment and layout expressions, FreeMarker `#include`,
  `#import`, and `get_optional_template`, Mustache partials `{{> name}}` and parents `{{< name}}`. A name that is not a
  plain path counts as a reference to every template, and so does a Mustache tag that changes the delimiters, because it
  hides the tags after it. Thymeleaf has a fixture application and mutants in the proof. FreeMarker and Mustache are
  covered by unit tests of the adapter only: no fixture application renders them, and no mutant edits them.
- A class that the scanner cannot decide on counts as a test, and is also listed in `undecidedTests` of `graph.json`. A
  class that certainly has a test is never listed there. Undecided are: a supertype from an unknown library, an unknown
  library annotation on the class, a field, or a method, at any depth of project annotations, and what else the JUnit
  vintage engine takes: `@RunWith`, `@Ignore` on the class, or a public method `suite()` without parameters. If the
  baseline graph lists a class as a test but the baseline inventory has no result of it, the complete recording settled
  that it has nothing to run: it is neither selected nor expected by `verify`, as long as the family has the same
  members, shapes and method bodies. With only a body change it is selected but may still have no result. Both
  exceptions require that the task finds tests in the same way
  (`TEST_DISCOVERY_CHANGED` in section 8). A filter that was active
  in the recording proves nothing about a run without it. With the same filter, the class stays unexpected, because a
  complete run with that filter would not run it either. A baseline that can be read but may not narrow the run
  (section 5) takes no class out of it (**Changed**): the class is selected, and `verify` does not expect a result
  of it while its family has the same members and shapes and the task finds its tests in the same way. Else
  every complete run without the seal key failed in a project whose task leaves a class out by its tag.
- A selected undecided class without a result passes `verify` with a notice, in scoped and full runs, if its task has the
  execution marker of this plan and the baseline inventory does not know the class as a test in any task. Any other selected
  class without a result fails the gate. The `Test` task must therefore finish and write its marker also if it
  finds no test at all, because the only selected class can be an undecided one.
- Every source set can have its own `package-info` and `module-info`. One node stands for all definitions of a name: its shape
  digest covers the class directory and digest of each, `sourceFile` is the first source, and the others are edges of kind
  `source`. Two different ordinary classes with one name are an error that names both files, with one exception.
- **Repeated compilation of tests (Changed).** Two or more test outputs can have different bytes for a class if
  every definition maps unambiguously to the same source file in the repository. Production classes and missing,
  different or ambiguous sources do not qualify. One node takes the union of the edges, supertypes, annotations,
  Spock features and fields. It is abstract only if every definition is abstract. Discovery and graph contributors
  see each compilation, including the other outputs of its task. A possible test in any compilation counts, and a
  definite test in any compilation settles discovery. Dispatch narrowing needs a single definition of the member,
  its enclosing test and its superclass.
  The shape, the shape with the abstract flag cleared and each method body are compared separately. Equal digests
  keep their single value. Otherwise the digest covers the values by sorted output label, including a missing
  method, so exchanging outputs counts as a change. The label uses the repository-relative directory, or the
  task names and directory name for an external output. Two external outputs with the same label and different
  bytes are an error. An edit of only a method body still uses `policy.bodyChanges` (section 8).
- Precompiled pages have no source file, and an edit of static HTML may leave their digest equal. The walk always starts at
  the `file:` node of a changed declared file too, not only at changed classes.

## 5. Baseline

A baseline is `coverage.json`, `graph.json`, and `receipt.json` (type `BASELINE`), all created by one green, complete,
sequential recording run on a **clean** commit `B`. The receipt seals the SHA-256 of the other two.

- **The diff always starts at `B`** (tree diff `B` to the working tree, untracked files included), not at the merge base.
  Anything else would miss changes between `B` and the merge base. `baseRef` is recorded for information only.
- The comparison uses an index of its own, filled from the commit, and reads the content of every tracked file once
  (`update-index --refresh`, then `diff`). The index of the user is not used: its flags `assume-unchanged` and
  `skip-worktree` hide edits, and its file sizes and times would let an edit pass that keeps both.
- **Nothing is written to the repository (Changed).** Git runs the clean filters of a repository when it compares
  files, and the filter of Git LFS installs its hooks in the directory that Git names for them. The engine names an
  empty temporary directory outside of the working tree (`core.hooksPath`), which it removes when it ends. It named
  `/dev/null`, which Git LFS created as `dev/` inside of a working tree on Windows, so that a `merge` afterwards
  saw uncommitted changes. Tested with the real Git LFS where it is installed: `graph`, `merge`, `plan`, `verify`,
  and `check-receipt` leave every file and directory of the repository, `.git` included and the object store of
  Git LFS excepted, as it was, apart from the outputs that the request names.
- **Submodules and other repositories inside the working tree (Changed).** Git answers for a submodule from the index
  of the submodule, with the same flags, so the engine does not ask it (`--ignore-submodules=all`) and looks itself:
  it compares each such repository with the commit that is checked out in it, with an index of its own, and so on for
  repositories inside of it. A submodule is no change only if its checked-out commit is the one that the compared
  commit records for it and no file in it differs. Otherwise its path is a changed file (`UNMAPPED_FILE`, so `FULL`),
  and the tree is dirty if that holds against `HEAD`. Its digest in `selection.json` stands for the checked-out commit
  and the content of every file that differs from it, so `verify` sees a later edit inside it. A repository that the
  compared commit does not record (not yet committed as a submodule, or not a submodule at all) counts as added in the
  same way. The files of such a repository that lie in a source directory are in the inventory of the source
  directories like all others (next item but one), wherever the source directory is: below the repository, the
  repository itself, or around it. They are not a part of its digest.
  A submodule that is not checked out does not have the files of its commit and counts as deleted: check
  the submodules out for the baseline and for every run, or the run is `FULL` and dirty. A submodule directory that
  has files but no repository (no `.git` in it) says nothing about a commit: it is a change whose digest stands for its
  files (**Changed**: it counted as deleted, with the same digest whatever the files were). A repository inside the
  tree that Git cannot read (no commit yet, damaged) fails the command with what Git says about it.
- **Edits while the engine compares (Changed).** The names of the files, the differences, and the checked-out commit are
  read at slightly different times, and so is each repository inside the working tree. One look therefore covers the
  whole tree: the repository and every repository inside it, with the checked-out commits, the differences against
  each compared commit, the SHA-256 of every file that differs, and which files of the source directories no commit
  contains. A capture counts only if two looks in a row are equal. Otherwise the later look is compared
  with one more, and after three unequal pairs the command fails (exit code 3) and names a path that changed. This
  rules out a result that combines a listing from before an edit with differences from after it, or one repository
  from before an edit with another one from after it. A later look uses the indexes of the first one, so it reads only
  the files whose size or time changed since, as Git does. Not seen: an edit after the last look (`verify` compares
  the digests of the plan with the files again and fails on a difference), an edit and its exact reversal between two
  looks, and an edit between two looks that keeps size and time of a file that equals its commit.
- **One inventory of the source directories (Changed).** Git compares a file with a commit after its own
  conversions and says nothing about a file that it ignores; a test reads bytes. So there is one inventory of what
  takes part in the build: every file below the source and resource directories of the request, with its path as it
  is spelled on disk and the SHA-256 of its bytes, whatever Git knows about it (the one part of a file that does not
  count is the time of the build in `META-INF/build-info.properties`, see "Time of the build"). An entry with the name
  `.git` is left out, a link to a file counts with the content that it leads to, and a file outside of the repository has the path
  that leads there from the top level (`../shared/src/A.java`). `sourcesDigest` of the graph is the digest of this
  inventory.
  **Links to directories (Changed).** A build reads through a symbolic link to a directory and through a junction
  of Windows, so the files behind it are in the inventory with paths below the link, also if a source directory
  itself is the link (such a link was one entry with a constant digest, and an edit behind it was not seen). A link
  that leads back into a directory that the walk is in has no end: the command fails with exit code 3 and names the
  link and where it leads. Two links to one directory are no loop. A link that leads nowhere is an entry that is no
  file. Tested with symbolic links where the user can create them and with junctions on Windows.
  It replaces the separate list of ignored files (`ignoredFiles`), and with it the rule that left out a source
  directory that Git ignores as a whole.
  - *Baseline (Changed).* `coverage.json` has `sourceFiles`, path to entry, as the files were when the recording was
    merged. An entry is the digest of the bytes of the file, or the digest of its bytes with `\n` for every `\r\n`
    followed by a blank and `lf` or `crlf`. The second form says that the file was a text with one kind of line
    ending throughout, and that this was the ending with which Git checks it out at that place. All other files
    have the first form: a file with both kinds of line endings or a single `\r`, a file that Git ignores, a file
    of a submodule or of another repository inside the tree, a file behind a link, and a tracked file with another
    ending than a checkout gives it. A baseline with `filesNotFromCheckout`, which this replaces, is
    `BASELINE_INVALID`: record a new one.
  - *Plan.* The inventory is read once, then Git is asked, and both are put together **once, before any policy rule,
    the append-only check, or the walk** looks at a change. To what Git reports the inventory adds: a file that the
    baseline does not have (added), a file that only the baseline has (deleted), and a file with another entry
    about which Git reports nothing (modified). A file is the same as in the baseline in exactly two cases
    (**Changed**):
    1. Its bytes are the same: the digest of its bytes, or the digest of its bytes with `\n` together with its own
       line ending, is the entry.
    2. Only the line ending differs, and both are those of a checkout: the entry has the second form, the file has
       the other ending throughout, the digest of its bytes with `\n` is the same, and the ending of the file is the
       one with which Git checks this path of `B` out in this working tree.

    Everything else is a change. Case 2 exists so that a baseline that was recorded on Linux does not make every
    plan `FULL` in a Windows checkout. Git is asked for it only if a file is such a candidate, once for all of
    them, and no filter runs: `ls-files --eol` on an index of `B` gives the line endings of the committed content and
    the attributes `text` and `eol` of each path, and `core.autocrlf` and `core.eol` give the rest. The ending is
    `\n` if the committed content has none or the attributes say `-text` or `eol=lf`, `\r\n` if the committed
    content has `\r\n` or the attributes say `eol=crlf`, what the two settings say for `text` and `text=auto`, and
    what `core.autocrlf` alone says without attributes. For committed content with both endings or a single `\r`,
    for other attributes, and for a setting that Git cannot read, there is no answer, and the file is a change.
    This replaces the comparison with the bytes that Git would write for the file, which ran the filters of the
    repository and also called a file the same after a change of `ident`, `working-tree-encoding`, or a filter,
    and with a pointer of Git LFS in place of the content. Tested with real Git: 11 attribute rules, 6 contents,
    and the values of the two settings, where the answer equals the ending of the file that `git checkout` wrote
    each time; recorded with `\n` and checked out with `core.autocrlf=true`, and the reverse, where the plan stays
    `SCOPED` with no changed source; a file with mixed line endings, a file with `ident`, with
    `working-tree-encoding`, with a filter, and a pointer of Git LFS, each of which is a change.
    A tracked file with another entry about which Git reports nothing is hard to find, because `git status` is empty.
    So a reason whose path begins at such a file (or that is about it, without a path) ends with the sentences
    `Git reports <path> as unchanged, but its bytes, usually its line endings, differ from the recording. Delete the
    file and restore it with git checkout. If it still differs, record a new baseline from a fresh checkout.`
    (**New**). Only the message differs from that of a change that Git reports
    (`fileThatGitCallsUnchangedChangesOnlyTheMessage`). `merge` prints a line that begins with `Warning:` with the
    number and up to five paths of the tracked files of the inventory that do not have the ending of a checkout,
    where Git names one (**New**); the recording succeeds as before.
  - *Attributes.* A changed file with the name `.gitattributes`, in any directory, is `UNMAPPED_FILE` and so `FULL`
    (**Changed**: it was ignored by default). It decides which bytes a checkout writes for other files, Git calls
    those files the same afterwards, and case 2 takes the ending of a checkout for granted. No option turns this
    off, `policy.ignored` included.
  - *Time of the build (Changed).* `springBoot { buildInfo() }` writes `META-INF/build-info.properties` into a
    directory that it adds to the resources, with the time of each build. Git ignores the file, the inventory has
    it, and it matches the rule `core:meta-inf`, so every plan of such a project was `FULL`. The inventory
    therefore leaves out one part of one file: in a file with the name `build-info.properties` in a directory with
    the name `META-INF`, the value of one standalone `build.time=` entry, and every line that is the comment with the
    date that `java.util.Properties` writes (`#` and the text of `Date.toString()`). The digest of such a file is
    that of its other bytes, in the baseline, in the plan, and in the verification alike, so `localFiles` and
    `sourceFilesSha256` have it in this form too. The names count as they are spelled, on every system.
    **Changed.** The key and its position stay. Only the canonical UTC instant with escaped
    colons that the writer produces is replaced by the epoch. A continuation, malformed escape, lone carriage
    return, mixed or missing line ending, duplicate timestamp or another value keeps the complete bytes.
    A file of more than 64 KiB is compared with all of its bytes.
    **Line endings (Changed).** The writer ends each line as its system does (`\r\n` on Windows, seen with
    Spring Boot 4.1.3), and Git, which ignores the file, converts nothing, so a baseline that was recorded on Linux
    made every plan on Windows `FULL`. A file that passes the checks above, which include one line ending
    throughout, therefore counts with `\n` for each line ending, with a time and without one. This is the limit of
    "Limits" below for this one file: a test that depends on the line endings of the file fails in a complete run
    on the other system as well. Tested in both directions with the file of the writer; a file with both line
    endings stays a change.
    Everything else in the file counts. If Git tracks the file and
    reports an edit, the edit is a change whatever it is. Tested with the writer that the Gradle task of Spring
    Boot 4.1.3 uses (`BuildPropertiesWriter`), which writes no comment, and with `Properties.store`: with only
    another time the plan is `SCOPED` with no test and no changed file, and a verification in a later build
    passes; another version, with which a test that reads it fails, is `FULL` with `POLICY_PATH`, and after the
    plan `WORKING_TREE_CHANGED`. Limit: a test that depends on the time of the build is not selected by a new time.
  - *Other files that a build writes.* Decided for each, with no other rule than the one above:
    - `META-INF/grails.build.info`: Grails 8.0.2 and 9.0.0-M1 write it into the output directory of the resources,
      which is not in the inventory, and without a time (seen in the builds of the fixtures, whose proofs select).
      `grails-plugin.xml` is written for a plugin; the fixtures are applications, so it was not seen here.
    - `git.properties` of the gradle-git-properties plugin: its commit and its time are new with every commit, and a
      test can read each entry, so no part of it can be left out safely. Where it is written is a setting of that
      plugin. In a resource directory of the request it is a change with each commit, so generate it only in
      the release build. `policy.ignored` may name it only if no production code depends on what changes in it, and
      Spring Boot reads this file for its info endpoint. Not tested with that plugin.
    - `spring-configuration-metadata.json` and other output of an annotation processor next to the classes: the
      class directories are not in the inventory. A source that a processor writes into a source directory counts
      by its classes: another time in a comment or in `@Generated(date = ...)`, which is not in the class, changes
      nothing (tested, "Test sources that Git does not track").
    - The manifest of the asset pipeline, and every other file below the build directory: not in the inventory
      unless the build names its directory as a source or resource directory. Then an entry that follows the
      content of another file changes with it, which is a change.
    - The manifest of a jar: no file of the inventory. A jar on the class path of the tests counts with the name
      and the digest that the build sends in `testTasks`, and the engine compares these strings; whether a time in
      a manifest changes that digest is decided where it is computed.

    For a file that changes with each build and that no rule can decide, the build configuration names it in
    `policy.ignored` (section 8, "Ignored files"), and the plan lists it in `ignoredChanges`.
  - A file that Git calls added, because `B` does not have it, but that the inventory of the baseline has (Git
    ignored it then and tracks it now) is the file of the baseline: with the same bytes it is no change, with other
    bytes it is modified, so that a test in it is an existing test and no new one.
  - A rename that differs only in case is a deletion and an addition, also where Git does not see it (not staged, on
    a file system that ignores case).
  - Such a change is a changed file like any other: it is in `changedFiles`, the policy rules, `policy.ignored`, and
    `sourceReadingTests` apply to it, and if nothing models it, it is an `UNMAPPED_FILE`. For a file that the
    checked-out commit does not contain, except a deletion reported by Git, the messages of `UNMAPPED_FILE` and
    `POLICY_PATH` explain the comparison with the baseline inventory, advise a reproducible output first, and say when
    `policy.ignored` may name the file. Such a file has one reason (**Changed**: it had both): if a rule matches it,
    `POLICY_PATH` says what the file is and what to do, and `UNMAPPED_FILE` is left out. A file of the commit that
    matches a rule and that nothing models still has both.
  - *Test sources that Git does not track.* The append-only check needs the earlier text, and `B` does not have it.
    An existing test source of that kind that was deleted is `TEST_WEAKENED`, and so is one that changed, with one
    exception for generated sources, which is decided with the compiled classes: every class that differs between
    the two graphs has a known source file, this file is not among them, and the head graph has classes from it. A
    generated test with a new time stamp in a comment therefore changes nothing, and one with another assertion
    escalates. The same holds for production code as for every source: a changed text with the same classes selects
    nothing. Tested with source directories below `build/` that Git ignores.
  - *Verification (Changed).* `selection.json` has `sourceFilesSha256`: one SHA-256 over the canonical JSON of path
    to digest of the bytes for the whole inventory, without the kill-switch files (it had `sourceFiles` with every
    file). It also has `localFiles`, path to digest: the files that the checked-out commit does not contain
    (ignored, not yet added, or spelled in another way than in the commit; a file of a submodule only if the commit
    of the submodule does not contain it). `fileDigests` stays what Git reports. `verify` computes the digest again
    in the same way. If it differs, it fails with `WORKING_TREE_CHANGED: <path> changed after the tests were
    selected.` for every path that it can name: a difference that Git reports, and a local file that was added,
    deleted, or has other bytes. If it can name none, a file of the commit changed in a way that Git calls equal,
    and one message says so without a path. No exception applies here: between plan and verification the bytes
    count, so an edit that Git calls equal and an edit of an ignored file are both found.
  - *Receipt.* `dirty` says what Git says: whether the files differ from the commit. A file that Git ignores and a
    difference in line endings that Git calls equal do not make the tree dirty. The receipt therefore has
    `sourceFilesSha256` of the plan, and `check-receipt` compares it with the plan and adds a `Note:` line that
    names up to ten of `localFiles`: the commit alone does not say everything that was tested.
  - *Key.* The baseline holds digests, never content. The digest of a file with few possible contents can be guessed,
    which matters for a committed baseline with local settings in it. If `TEST_GATE_SEAL_KEY` is set, every digest
    of a file in `coverage.json`, in `localFiles`, and behind `sourceFilesSha256` is the HMAC-SHA-256 of
    `file <sha256>` with that key and no plain digest (**Changed**: the plan had plain digests); without a key
    the digests are plain. A plan and its verification therefore need the same key. `selection.json` has `seal`
    (**Changed**: new): `sha256` without a key, or `hmac-sha256` with a fingerprint of the key, which is an HMAC
    of a fixed text. `verify` fails with `SEAL_CHANGED` if its own value differs, and says whether a key was
    added, removed, or replaced; the inventory is not compared then. The engine has these two states only: a plan
    without any seal does not exist.
  - *The files of the baseline.* `coverage.json` and `graph.json` are committed, so a checkout can convert their line
    endings too. They are hashed and parsed with `\r\n` read as `\n`; canonical JSON has neither inside of a string.
  - *Cost (Changed).* Measured for 3300 files (3000 classes and 300 tests with short paths, one changed class)
    against the engine of commit `fef6916`, on Windows 11 with Git 2.45.1 and Java 21, cold engine processes,
    both engines in turn in one run. `coverage.json` grows from 509 KB to 519 KB (three or five bytes for the line
    ending of each file of a checkout), and `selection.json` shrinks from 338 KB to 2 KB, because it has one digest
    for the inventory. Times of commit `0e3dc7c`, median of 7 (`merge`: of 3), processor load 1 percent before
    and after the run: `graph` 1.37 s before and 1.44 s after, `merge` 1.71 s and 1.92 s, `plan` 1.23 s and
    1.14 s, `verify` 1.01 s and 0.92 s, and `plan` in a checkout with other line endings than those of the
    baseline 1.90 s. `merge` and such a `plan` ask Git once for the line endings of all files (`ls-files --eol`,
    which reads each file); no command asks Git for the content of a file any more. The second digest of a file
    is computed only for a file with a carriage return or with more than 64 KiB (commit `cdb85cb`). Without that,
    at commit `cb695dc` and a load of 23 to 31 percent, `plan` took 1.64 s against 1.48 s and `verify` 1.26 s
    against 1.14 s.
  - *Limits.* Files of a submodule or of another repository inside the tree, files behind a link, and files that Git
    ignores are compared by their bytes only, so a checkout of a submodule with other line endings is a change. A
    file that was recorded as a checkout and has the line ending of a checkout here counts as unchanged although
    its bytes differ between the two systems: a test that depends on the line endings of its platform fails in a
    complete run there as well, whatever was changed. That holds for the files that `sourceReadingTests` and
    `alwaysFullRun` name as well: comparing those by their bytes would make every plan `FULL` in a checkout with
    the other line endings. What a checkout writes is taken from the commit, the committed attribute files, and
    `core.autocrlf` and `core.eol` of this clone. Attributes in `.git/info/attributes` or in a file that
    `core.attributesFile` names are used as they are now, and a change of them or of the two settings is not seen
    as a change: after one, a file can be called the same although a checkout with the old settings wrote other
    line endings, as between two systems. A Git that was built for another system than the one that Java reports
    (Cygwin or MSYS2 on Windows) writes other native line endings than assumed; this is not tested. A file system
    that reports names in another Unicode normal form than the one that recorded the baseline (HFS+) shows such a
    name as deleted and added; this is not tested. The inventory is that of the source directories of
    the request: a build that adds or removes one adds or removes its files. A generated file in a source
    directory that is no source of a class, such as a resource with a time stamp, is a change each time it is
    written with other bytes. The first advice is a reproducible output: the same bytes in every build. Only if no
    production code depends on what changes in the file, `policy.ignored` may name it: the gate then sees no change of
    it at all. For a file that Git does not track the entry also leaves out the rules of the core and of the adapters
    (**Changed**: a file below `META-INF` stayed `POLICY_PATH`). The time in `META-INF/build-info.properties` needs
    no setting ("Time of the build"). A checkout whose directories are spelled in another case
    than in the commit (possible where the file system ignores case, after a rename that changed only the case)
    shows their files as deleted and added until the directory is renamed. The inventory is that of the checkout
    that recorded the baseline: with a baseline from another machine, a local file that Git ignores counts as added
    until `policy.ignored` names it. Not seen at all, because only Git looks there: outside of the source and
    resource directories, a file that Git ignores and that a test reads by its path (`.env` in the project
    directory), a difference that Git calls equal (line endings, and what a filter or another conversion
    changes), and a rename that differs only in case and is not staged. Build output is ignored in the same way
    and changes all the time, so nothing tells the two apart.
- **Readable and trusted (Changed).** Two questions about a baseline were one, and a baseline that could not narrow
  a run was dropped, so that the run was compared with nothing: a known test that was disabled passed. They are
  separate now.
  - *Can it be read?* `coverage.json` and `graph.json` exist, can be parsed, are from the same commit, and are from
    a green run. Then `selection.json` names both (`baselineCoverageSha256`, `baselineGraphSha256`), whatever else
    is wrong, and `verify` compares the run with the tests of the baseline: `NEW_SKIP`, `FEWER_TESTS`, the
    account of section 9 ("What the baseline still owes"), and `BASELINE_CHANGED` if the file is another one by then. The plan
    takes from it which tests there are (**Changed**: it took them from the head graph alone): a class of the
    baseline that still exists is selected also if the graph finds no test in it any more, unless the graph found
    its tests at the baseline and the plan names the edit that removed them (section 9, classes without a result),
    and a class in which the recording found no test needs no result (section 4).
  - *May it narrow the run?* Only if also its receipt is acceptable (`BASELINE_UNSEALED`, or `BASELINE_INVALID` for a
    receipt that is damaged or describes other files), `B` is in the clone (`BASELINE_COMMIT_UNAVAILABLE`), and the
    toolchain is the recorded one (`TOOLCHAIN_MISMATCH`). Otherwise the run is `FULL` with that reason. With a
    toolchain mismatch the sources are still compared with `B`, so the append-only check runs and `baseCommit` is set.
    With the other three reasons nothing vouches for `B` or `B` is not there: `baseCommit` is `null`, no source is
    compared, and no edit of a test is known. `verify` therefore excuses no missing test there: `FEWER_TESTS` fails
    also for a test whose source was edited. It also goes through every class of the baseline, not only those with
    a result (**Changed**): a class with results in the baseline that has none in this run and is not selected
    fails with `FEWER_TESTS`, which covers a
    deleted test class and a task that does not take part any more while no other task runs its tests; a class that lost its only test is selected and
    fails with `TEST_NOT_EXECUTED`. Each of these messages ends with the reason of the plan and what to do: for
    `BASELINE_COMMIT_UNAVAILABLE` to fetch the history, for `BASELINE_UNSEALED` that a run which can check the seal
    decides, normally that of CI with the seal key. With a base commit a named edit can explain a deletion. If a
    recorded class loses its compiled output without a named edit of its source, the plan requires a full run
    and the class still owes its results (section 9). An unresolved source cannot explain a deletion.
  - *Not readable* (`BASELINE_MISSING`; `BASELINE_INVALID` for a file that cannot be parsed, files of two commits, or
    a red recording): there is nothing to compare with, both members are `null`, and the run is `FULL`. Known limit:
    whoever deletes or damages the files of the baseline turns the comparison off. The plan says so with its reason,
    and the files are committed, so the commit shows it.
  - The engine compares the toolchain as a map of strings. Another key and another
    value are both a `TOOLCHAIN_MISMATCH`. The build decides the keys except for the recording policy digest in section 9
    (**Changed**: this said that the Gradle plugin sends `java:<task path>`). Tested with such a key for each test
    task, a renamed key, and another value: after either, a test of
    the baseline that is disabled fails with `NEW_SKIP`, and one that is missing fails with `FEWER_TESTS`; the same
    for a deleted receipt, a receipt with another seal, a receipt that describes other files, and a baseline whose
    commit is not in the clone. For a baseline with a key that the run lacks and for one whose commit is not in the
    clone, also: a test class that was deleted or lost its only test fails, and a class that the task leaves out by
    a tag passes without a result until it gets another test.
- A dirty recording is refused by `merge`.
- `merge` refuses a recording with a test class that a shard names and that has no result in the test owners
  (**Changed**: in the reports). The message says so and what to do: give the class a test, or leave it out of the
  task. A class whose only test is a `@TestFactory` without tests is no such case (**Changed**): Gradle 9.0.0 writes
  no report of it, but the test owners have the factory with every version (section 9), as one test that ran.
- Defaults: `.test-gate/baseline/`. The kill-switch defaults to `.test-gate/killswitch.json` (**Changed**: the build
  directory is not durable, `clean` would clear a tripped switch silently).

- `coverage.json` (`schemaVersion` 4, **Changed**) stores `bootMethods` per test task: test task path to class internal
  name to sorted method list (`name + descriptor`, or `*` if unknown), for every task that ran a test JVM in the
  recording. A task in which no code ran at startup has an empty object (`{}`).
- `coverage.json` also stores `compilingTests` (**New**): the test classes that compiled another version of a project class
  at run time, or ran one (section 7). Each must be a recorded test class, or the merge is refused.
- `coverage.json` also stores `testTasks`: what decides, apart from the code of the project, which tests a task finds and
  what they run against. `discovery` has the include and exclude patterns, the filter patterns, tags, engines, test
  framework, `scanForTestClasses`, `enableAssertions`, `modularity.inferModulePath`, `defaultCharacterEncoding`,
  `java` (the Java that runs the tests of the task, section 10), explicitly named task system properties,
  and `junitOptions`: every place that gives the test JVM a
  `junit.*` system property, with the complete logical argument and nothing of the text around it (section 10).
  `excluded` has the
  classes that the patterns leave out, because a pattern can be a closure without a comparable name. Nested classes have
  entries of their own: a helper can be a candidate although its test is not. `classpath`
  has the name and the SHA-256 of each file on the runtime class path, in order, and of each file that the manifest of
  one of them names (`Class-Path`), without the class and resource
  directories of the project and without the recorder. A jar of a source set of the project counts as the directories
  that it was built from, in a recording and in a gate run alike, so an additional output directory of a source set
  (`output.dir`) is listed in both.
- Every participating task must have finished in this recording. The only exception is a task that has no class to look at,
  which Gradle does not run.
- `merge` prepares the three files in the build directory and replaces the old ones only after every check. If one cannot be
  replaced, the old ones come back.

**Not compared**, because it differs between machines without a reason, or can be a secret: environment variables,
`jvmArgs`, and system properties, apart from `junit.*` options and entries of `Test.systemProperties` named in
`testGate.comparedSystemProperties` (section 10). Values from
outside the repository that `processResources` or a
generator writes into the outputs of the project are not compared either. If such a value matters to tests, keep it in a file
of the repository.

A plain SHA-256 seal detects corruption and mix-ups. It is no protection against somebody who can rewrite the files; only
the optional HMAC is (key from the environment variable `TEST_GATE_SEAL_KEY`, never on a command line or in a file).
Never call the plain seal a signature.

## 6. Boot isolation (**Changed**: method level)

Spring creates every bean at boot, so a class-level boot set would turn each service or controller edit into a full run.
The boot set therefore stores the **methods** that were entered in a boot window, recorded **per test task** (**Changed**,
`coverage.json`, since `schemaVersion` 3). In `coverage.json`, `bootMethods` maps each test task path to class internal name to
sorted method names (`name + descriptor`, or `*`), with an empty object for a task in which no code ran at startup. Each
test task runs in JVMs of its own, so what ran at boot in one task has no effect on the tests of another. The boot set
can also contain code that computes a result a framework keeps for later callers, for example through `@Cacheable`. The
engine cannot tell which of the two put a method in the set.

Four rules are evaluated **per test task**: `BOOT_METHOD_CHANGED` (rule 1), `BOOT_SHAPE_CHANGED` (rules 2 and 4),
`BOOT_READS_CLASSES` (rule 7), and `BOOT_VIEW_CHANGED` (views and templates below). If a task's boot set triggers one of
them, all tests of that task are selected (with that code in `testReasons`), while tests of unaffected tasks are selected
as for any other change. The plan escalates to `FULL` only if every participating task with tests is affected, if a
participating task has no entry in `bootMethods`, or if no participating task is affected while the union across tasks
matched. The start of a context can use a class without running it: it reads its members,
or a static field with a value that an earlier test made. So if some tasks run completely, the context tests of every
other task are selected too if any class that is connected with a change, over any number of edges, has boot methods in
that task (`ImpactSelector.chooseContextTests`). A class of an affected task without tests in the recording is selected too, because a condition can have disabled
it with something that the context made at its start; it is in `mayNotRun`. That is a reason for the affected task only: a class
that other tasks also look at is selected there only for a reason of its own (**Changed**,
`startupCodeOfATaskDoesNotSelectItsClassesInAnotherTask`). A class that the filter of the affected task leaves out by its
name is not selected: a pattern of the form `*Name` where `Name` is the simple name of a class
(`startupCodeOfATaskDoesNotSelectWhatItsFilterLeavesOut`). Every other pattern may mean a method and says nothing. The other four rules always escalate to `FULL`: `FRAMEWORK_CLASS_CHANGED` (rule 3), `DISCOVERABLE_CLASS`
(rule 5), `INITIALIZER_CHANGED` (rule 6), and `MODULE_CHANGED`.

Apply the rules to a changed class `C` when one of these holds:

1. `C` has boot methods, and one of them has a changed or missing body, or they are unknown (`*`).
2. The shape of `C` changed, and `C` or a project subtype of `C` has boot methods.
3. The shape of `C` changed, or `C` was added or deleted, and `C` has framework-visible annotations (Spring, Jakarta, or a
   project annotation that is itself annotated with one). Component scanning and auto-configuration would see it.
   **Test containers (Changed: narrower).** A test class is on the class path of every other test, and component
   scanning takes it for a bean if it carries a stereotype. So only types count as harmless on it that register the
   class nowhere and leave nothing behind that is meant for the rest of the JVM:
   the test support of Spring Framework (`org/springframework/test/`), of Spring Boot (the `test` packages of its
   modules, `org/springframework/boot/**/test/`, without `@TestConfiguration` and `@TestComponent`, which are
   stereotypes that a scan without the filter of Spring Boot takes), and of Spring Security
   (`org/springframework/security/test/context/support/`); `@ServiceConnection` and `@ImportTestcontainers` (the
   container itself is a static field, see rule 6); injection points (`@Autowired`, `@Value`, `@Qualifier`, `@Inject`,
   `@Resource`, `@PersistenceContext`, `@PersistenceUnit`); `@Import`; `@Transactional` of Spring and Jakarta; and the
   test support of Grails (`grails/testing/`, `org/grails/testing/`, `grails/plugin/geb/`, `@Rollback` and
   `@Transactional` of GORM, and `ApplicationContextAware`, which `@Integration` adds to the class).
   Everything else stays visible on a test class too, for example `jakarta.inject.Named` and
   `jakarta.annotation.ManagedBean` (stereotypes for component scanning), `@Component`, `@Configuration`, the test
   packages of other Spring projects (`@EmbeddedKafka` sets system properties for the JVM; the others were not
   examined), the rest of `org/springframework/boot/testcontainers/`, and `grails/test/`.
   The exemption is for the class that holds the tests: a top-level test class, a member class with JUnit's `@Nested`
   below it, and anonymous and local classes of these (a scanner takes none of them, they need their outer instance).
   Any other class inside a test, such as a static helper or a nested configuration, and a class of a test source set
   that contains no test, are judged like production code.
   Tested with the real component scanning of Spring: a new test class with `@Named`, and a `@TestConfiguration` nested
   in a new test, become beans and break an existing test that scans the package, and the plan is `FULL`; a new test
   class with `@SpringBootTest`, `@Import`, `@Autowired`, `@Inject`, and `@PersistenceContext`, also in a `@Nested`
   and an anonymous class, is no bean and stays scoped. The other entries rest on what the types do in their
   libraries; the fixtures use `@SpringBootTest`, `@AutoConfigureMockMvc`, `@WebMvcTest`, `@DirtiesContext`,
   `@ActiveProfiles`, `@MockitoBean`, `@Autowired`, `@Import`, and the unit and integration support of Grails.
   Cost: adding a test method changes the shape of its class, so a test class with a type that is not in the list
   (a nested `@Configuration`, `@EmbeddedKafka`, `@ApplicationModuleTest`) runs everything when it gains a test.
   **Annotations of libraries (Changed).** The name of an annotation of a library says nothing: a stereotype can be
   behind it (`@interface SharedComponent` that carries `@Component`), and component scanning then takes the class,
   a test class included. So the engine reads what such an annotation is composed of. The plan request can have
   `testClasspath`: test task path to the absolute paths of the files and class directories of its runtime class
   path, in order. For an annotation type that occurs on a changed class and belongs neither to the project, nor to a
   framework (Spring, Jakarta, `javax.inject`, Grails, AspectJ, Hibernate), nor to a library that is known to
   register nothing (the JDK, Groovy, Kotlin, Lombok, JetBrains and JSpecify annotations, Jackson, Checker Framework,
   SpotBugs, Error Prone, API Guardian, JUnit, Spock), the class file of the type is read from these entries, and so
   are the annotations that it carries, recursively. Nothing else of the class path is read. Each test task has its
   own class path, and a class loader takes a type from the first entry that has it, so the type is looked up **for
   each task, in the order of its class path** (**Changed**: the class paths of all tasks were one list, and the first
   hit hid the others). The annotation makes the class visible if a framework type is behind it in the class path
   of any task (on a test container one that is not in the list above), with a message that names both. A task
   whose class path does not have the type says nothing: the JVM drops an annotation whose type is missing. It also
   makes the class visible, with a message that says that it cannot be read, if no class path has the type, if a
   class file of it cannot be read, or if the first archive that has the name is a multi-release archive
   (`Multi-Release: true` in its manifest) with an entry for the type below `META-INF/versions/`: which of the two
   the tests load depends on the Java version that runs them (**Changed**: the base entry was read). A class
   loader also follows the attribute `Class-Path` in the manifest of an archive, before it goes on to the next
   entry. The build is expected to name what it leads to in `testClasspath`, in that order. If the lookup comes to an
   archive whose manifest refers to a file that exists and that the class path of the task does not have at
   the expected position (depth first, before the next sibling), or to
   something that is no file, the type cannot be read (**Changed**: the references were not looked at). A
   reference to a file that does not exist is skipped, as a class loader does, and an entry before the archive
   that has the type decides. Without
   `testClasspath` nothing can be read, so every such annotation counts: a build should always send it. On a class of the application the annotation counts in any case if the recording
   saw a shared context, as before: a library can act on its annotation by name, as an aspect does, and a class of
   the application can be a bean of that context. Without a shared context its composition decides (**Changed**: it
   did not count there at all). The lists of types above cannot become shorter through this: a framework type acts
   by its name, through registration files, or through a listener, and not through what it is composed of
   (`@Entity`, `@EmbeddedKafka`). Tested with a real library and the real component scanning of Spring: a new test
   class with a library annotation that carries `@Component`, directly or through a second library annotation, from
   a class directory and from a jar, becomes a bean, breaks a test that scans the package, and the plan is `FULL`; a
   library annotation that carries nothing of a framework leaves the plan scoped; without the class path, or without
   the library on it, the plan is `FULL`; with two tasks of which only one has the stereotype behind the annotation,
   in either order, with a multi-release jar that has another version of the annotation, and with a jar whose manifest
   leads to the stereotype in a jar that the class path does not name, the plan is `FULL`. Not covered: a stereotype that a test class inherits from a library
   superclass through an `@Inherited` annotation; the supertypes of library types are not read.
   **Not modeled:** what one test leaves behind for another in the same JVM or outside of it: rows in a shared
   database or container, static fields, system properties, a broker, a context that two tests share through the
   context cache, or a context that a new test adds to the cache and that evicts or blocks the port of another. Such
   tests depend on their order already in a full run, and a scoped run shows only what its tests do together. Also not
   modeled: a test task that reads what another test task wrote (a generated file, a shared database). A startup
   change that alters it runs only the tasks that ran the startup code.
4. The shape of an interface or annotation type changed, and a class with boot methods depends on it directly.
5. `C` was added or deleted and some class names it in a string constant (edge kind `name`, for example
   `@ConditionalOnClass(name = "p.Feature")`). This includes classes from test sources. For production code only,
   also escalate when no other class refers to it (it can only be discovered).
6. The body of a `<clinit>` that ran during the recording changed. A static initializer runs once per JVM, so later tests
   depend on it without a trace (code `INITIALIZER_CHANGED`). Compile-time constants are not affected: they have no body.
   A `<clinit>` that provably only fills the `$const$` fields of Groovy number literals counts as absent, also in the
   shape: the digests of the methods that use the literals contain their values.

7. Any class changed, or a source file of a class changed (section 4), and a class with a `scans` edge has a boot
   method, also if that is only a constructor (code `BOOT_READS_CLASSES`). It may have read every class file while the
   context booted.

A change that hits none of these changed no method body that the recorded boot executed, and no shape, annotation, or
name that these rules connect with a boot. That is what the rules cover, not a proof that the boot is the same: the
boot of the changed code can take another path than the recorded one for reasons that no rule sees, for example a
class that a library finds in a way that is not listed in section 4, a name that is put together at run time, or a
value that the recording did not read because a condition was different. With `escalateOnBootSetTouch = false`, select
all `contextTests` instead of running whole tasks or escalating to `FULL` (except for `INITIALIZER_CHANGED` and
`MODULE_CHANGED`).

For changed non-class nodes (templates), walk backwards; reaching a class with boot methods other than constructors and
static initializers triggers `BOOT_VIEW_CHANGED` for each affected task (and escalates to `FULL` when every task is
affected). Plain setters and compiler-generated Groovy methods (`$...`, meta class access, accessors of trait
fields, `__$swapInit`) do not count as boot methods for this walk: injection runs them on every bean. A precompiled view class
with any boot method triggers `BOOT_VIEW_CHANGED` in the same way.

**Views of controllers (Changed): evidence.** The walk goes from `route:controller-views/X` to `X` only if `X` or a nested class
of it has another boot method than those above, or an unknown one. All views of `X` then count as boot views, because which of them
it rendered is unknown. This holds for each adapter. A getter counts as another method, since it may do anything. Grails
interceptors and tag libraries have direct edges to their pages and never had this exemption. For GSP files with evidence of their
own, the next paragraph decides first. Known limit: a constructor or setter that renders a view itself, without another
method of the project, does not count, for controllers as for all other classes.

**GSP files (Changed): evidence instead of references.** The recorder sees each page run. The walk therefore does not start at a
changed GSP file that has a page class in both the base and the head graph (`gsp-class` edge), unless that class or a nested
class of it has a boot method. `<clinit>` alone does not count for the page class: `GroovyPageMetaInfo` initializes it to
read its static fields, and only `run()` writes text. It does not matter then what refers to the file: a tag library that was only created at boot, a
class that ran at boot, or a page that ran at boot and skipped a conditional include. A partial or layout that was rendered as
part of another page at boot has boot methods of its own, and a page that gets a new include is itself changed.
References still decide for added, deleted, renamed, and unanalyzable pages, for all other template engines, and for
pages that a class may read as text (kind `reads`) if such a class, a class that inherits from it, or a class that refers to
one of these directly has any boot method. The Grails adapter adds `class:X -> file:<page>` of kind `reads` next to `renders` if `X` or a nested
class has a string constant with `.gsp` or `grails-app/views`; rendering needs neither. Controllers and URL mappings render
through routes and get only `reads`, for the pages that such a constant itself means. If it means none, as `.gsp` alone, the
other constants with a slash in `X` and its nested classes count too. Known limit: code at boot that reads the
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

A consequence for the statistics (`stats` of a shard, which only the tests of the recorder read): a context that the
cache has evicted and that another test class boots again counts in `boots` and in `evictions`, because only the
classes of the project could say that the two configurations are equal
(`returningToAnEvictedContextIsABootAndAnEviction`). The number `reboots` is gone (**Changed**): it counted another boot
for the same configuration object, and no part of the gate used it.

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
   One that is left without being destroyed is not kept if **the recorder finds nothing that reaches it** any more
   (**Changed**: a single test class that forgot to close a context made every later one of its JVM a context user). It
   is decided when the next test class starts, or when the test plan ends, because the engine still holds the test
   instance when it reports the end of a class. What an initializer of a `@Shared` field made waits for the end of its
   own class (`whatASharedInitializerMadeIsDecidedAfterItsOwnTestClass`). The recorder then runs the garbage collector,
   only if something was left, and asks weak references. The container counts as destroyed in its test class if they
   show that nothing reaches it, nor an object that one of its windows returned, nor the same of a container that
   belongs to it. Not asked are strings, numbers, `Boolean`, `Character`, enum constants, classes, and class loaders,
   which the JVM often keeps for itself. Containers belong together if their windows were open at the same time: a
   context and its bean factory, an application and its context. So what a refresh, a listener of it, or a runner did to
   a bean stays in the boot set as long as something reaches the bean
   (`aContextIsKeptWhileSomethingReachesABeanOfItsBeanFactory`,
   `anApplicationIsKeptWhileSomethingReachesABeanOfItsContext`,
   `whatAContextDidToABeanThatOutlivesItBelongsToTheBootSet`,
   `whatAnApplicationDidToABeanThatOutlivesItBelongsToTheBootSet`). The returned objects count only if project code ran
   in the windows of the container: Spring reads its SQL error codes with a bean factory of its own and keeps them in a
   static field, which concerns no project (`whatAContainerMadeWithoutCodeOfTheProjectDoesNotKeepIt`,
   `theErrorCodesOfSpringJdbcMakeNoUsers`). These codes do not count either if project code ran meanwhile, for example a
   filter of the log, unless the class path has a table of the project, `sql-error-codes.xml` (**Changed**: one database error made
   hundreds of later unit tests context users, `theErrorCodesMakeNoUsersIfCodeOfTheProjectRunsMeanwhile`,
   `errorCodesFromATableOfTheProjectBelongToTheBootSet`, `errorCodesThatTheProjectMakesBelongToTheBootSet`). If that table
   has only rows with codes and names of translators (`ErrorCodeTable`), what ran while Spring read it, the constructors of
   the translators, is in the boot set, but later test classes are no context users for it, because Spring never asks that
   factory again (**Changed**, `aTranslatorInATableOfTheProjectMakesNoUsers`). Two things are missed there: a change of a
   class that such a constructor only looks at, and, with `escalateOnBootSetTouch = false`, a change of the constructor,
   for all but the test class that read the table first. If one of these is still reached, through a static field, a thread, a cache,
   or a shutdown hook, the container is kept as before, and so is one with an open window, one with more than 10,000
   such objects, and every one in a JVM that does not collect on request (`-XX:+DisableExplicitGC`,
   `aJvmThatDoesNotCollectOnRequestKeepsEverything`). What ran for it is in the coverage of its test class in each case.
   A container that is kept for all test classes ends in the same way at a later decision
   (`aContainerThatNothingReachesWhenTheNextTestClassStartsBelongsToItsTestClass`,
   `aContainerThatIsStillReachedWhenTheNextTestClassStartsIsKept`, `aContainerIsKeptWhileSomethingReachesWhatItMade`,
   `aWindowThatIsStillOpenKeepsAContainerThatNothingReaches`,
   `aBeanFactoryThatNothingReachesAfterItsTestClassHasNoOtherUsers`,
   `aBeanThatOutlivesItsBeanFactoryBelongsToTheBootSet`). What this cannot see is in the known limits below.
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
| `REQUEST`, `SCHEDULED` (**New**) | `CoyoteAdapter` of Tomcat, `ScheduledMethodRunnable` of Spring | `service(Request, Response)V`, `run()V` | no window: what the thread does has a beginning of its own ("Other threads during a window" below) |

A row with a class is observed only as a whole (**Changed**): the class must have a method for **each** method name
of the row, and each such method must contain every call inside of it that the row needs (`Inside.required`). One
validation says so, `ContextLoadTransformer.problems`, and both sides use it. At run time each of its findings makes
the recording uncertain and names the row, the method, and the missing call or name, so a version of a library that
renames one of several methods, or a call inside of a method, does not go half observed
(`aClassThatLacksAPartOfItsRowMakesTheRecordingUncertain`, with `getCacheOperations` renamed in the cache aspect and
`findPropertyTypeSerializer` renamed in Jackson). `OperationTest` asks the same question about the class files of the
lowest and of the newest versions that the tests use (Spring Framework 7.0.11 and 7.1.0, Spring Boot 4.1.3 and 4.2.0,
Jackson 3.1.5 and 3.3.1, Jackson 2.21.9 and 2.23.1, Hibernate Validator 9.1.6, the URL mappings of Grails 8.1.1 and
9.0.0-M1, Servlet API 6.1.0, Tomcat 11.0.27 and 11.0.30), and fails if a row is not observed there. The exceptions are
explicit in the table:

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
`FORMAT_PARSER`, `REQUEST`, and `SCHEDULED` are tested in this way only; the others also have a test with test classes
that share what is kept (`RecordedBootTest`). `URL_MAPPING` has the mutant `tracking-code-rule` of the Grails sample,
and the veto of a cache entry has the mutant `samples-run-low-sooner` of the Spring sample.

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

The test JVMs of a task read these class files once between them (**Changed**: each JVM read all of them). The first one
that needs the supertypes takes a file lock, reads the class files, and writes the supertypes to
`<testgate.classes>.supertypes`, beside the list of the class directories; the others wait for the lock and read that
file (`theTestJvmsOfATaskReadTheClassFilesOnce`). The file names the state that it was made from, a SHA-256 of the path,
the size, and the time of each class file and of the time of the list, and it ends with a SHA-256 of its content. The
plugin writes the list anew for each recording, so nothing from an earlier one is used, and it
deletes the old file first (`whatTheTestJvmsOfAnEarlierRecordingSharedIsGone`). With another state, with damage,
or where the file cannot be read, locked, or written, a JVM reads the class files itself
(`whatAnotherStateOfTheProjectLeftIsNotUsed`, `aSharedFileThatCannotBeUsedChangesNothing`). If a class file cannot be
read, nothing is shared, and each JVM reports it (`aClassFileThatCannotBeReadIsReportedByEachJvm`). A class that is
loaded is compared with its own class file as before, so this file decides only which methods are callbacks.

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

**Other threads during a window (New).** A window can hand its work to any thread, so what other threads run while it
is open belongs to it. Two kinds of threads are the exception, because they are busy with something that has a beginning
of its own, and nobody hands them a task in the middle of it: the thread that runs the test class, and a thread inside
of `REQUEST` or `SCHEDULED`. Without the exception, a suite whose application gets requests from a browser has much of
the code of its requests in the boot set, only because some callback was open on another thread at that moment. A hit
of such a thread belongs to the test classes alone (`whatARequestRunsIsNoPartOfTheWindowOfAnotherThread`,
`whatTheTestRunsIsNoPartOfTheWindowOfAnotherThread`), unless one of these holds (`OpenWindows`):

- the thread has a window open itself;
- a context boots, or a window is open whose thread is not known: that of a future, or one more than the 64 for which
  there is a place (`aRequestDuringABootOrTheWindowOfAFutureBelongsToIt`);
- the thread of an open window can be waiting for it. The recorder looks at the state and the stack of that thread
  (`aRequestThatTheWindowMayWaitForBelongsToIt`):
  - It is parked, blocked, or asleep: yes. Not if it is in the code of the recorder: a window opens and closes with a
    lock of the recorder, which has no result for anybody.
  - It waits in the network code of the JDK: yes, also if the work of the other thread began before the window. A test
    can be the server that answers, and the client of a broker gets what any thread sends.
  - It is anywhere in a client (a class with `client` in its name, OkHttp, the network code of the JDK): yes, if the
    work of the other thread began after the window opened.
  - Between the code of the JDK and that of the project it is in the driver of a relational database (the list is in
    `OpenWindows`): no, also if it reads from the network. The client of a store with queues or messages, such as Redis, is not on the list, because a
    request can answer through the store.
  - It has no stack: yes.

  The question is asked again for each call, because the thread may begin to wait at any time
  (`whatWasNoPartOfTheWindowBecomesOneWhenItsThreadWaits`,
  `aRequestBelongsToTheWindowAsSoonAsItsThreadReadsTheAnswer`). After 10,000 questions in a request or in a test class,
  the rest belongs to the window (`afterManyQuestionsTheRestOfARequestBelongsToTheWindow`);
- a window returns a `CompletableFuture` or another asynchronous result, complete or not. Its value can come from an
  action that the window attached to something that the test or a request completed, on their thread. Then all that
  went aside in this test class belongs to the window too (`whatRanBeforeAWindowReturnsAFutureBelongsToIt`).

Every other thread counts as before, that of an executor or of another server for example
(`whatAnyOtherThreadRunsBelongsToTheWindow`): only Tomcat has the row. One gap is known, in three forms: a test, a
request, or a scheduled call can enter a method that makes a kept value before the thread of the window is seen waiting
for it. The time of the entry counts, so the method can be missed even if that thread waits later until the value
arrives. The forms are a value that is handed over through a queue or a field; a request that the window sends to the
application itself, if it does something else until the code of the request has begun (or writes the request to a socket
with code of the project, in the moment between the request and the wait); and an action that the window attaches to a
future, which the other thread completes, if the window returns no future itself. For the user, `alwaysFullRun` is the
way out.

No callbacks are:

- a method that only a type of the JDK declares (`Supplier.get`, `Comparator.compare`, `toString`);
- a method without a result;
- a lambda, a method reference, and a Groovy closure. They are methods of the class that makes them, or override
  nothing that a library declares. The compiler writes methods named `call` into the closures of statically compiled
  code, which do override those of `Closure`: a class that the compiler wrote for a closure (superclass `Closure`,
  interface `GeneratedClosure`) has no callback, and a subclass of `Closure` that is written by hand can have some
  (**Changed**, `aClosureThatTheCompilerWroteIsNoCallback`). So a result that a library keeps, for example a
  `FutureTask` around a closure, belongs to the test that computed it, as for a lambda. This is one of the known limits
  below;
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
  `HandlerInterceptor.preHandle`, `HandlerExceptionResolver.resolveException`,
  `OncePerRequestFilter.shouldNotFilter`, `before` and `after` of a Grails interceptor, and of the reactive stack of Spring,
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
  library type that declares the method. If several supertypes declare it, the entry needs the topmost one, also when
  that is a type of the JDK that a library type has as a supertype: whoever holds the object by a supertype that is not
  named may keep the result. `DelegatingDataSource.getConnection` of Spring therefore has no effect, and
  `javax.sql.DataSource.getConnection` has (`anEntryNeedsTheTopmostTypeThatDeclaresTheMethod`). An entry of a project names one type, and only the list of the recorder
  may speak for all types (**Changed**): `*.load` would otherwise take every method of that name out of the
  callbacks (`anEntryOfAProjectNamesOneType`). Section 9 has the form of an entry and how the engine binds the
  list to the baseline, section 10 how the plugin passes it. The recorder reads it from the system property
  `testgate.perCallCallbacks`, with commas between the entries, and trims and skips nothing: an entry that is not
  of that form, an empty one included, makes the recording uncertain and adds nothing
  (`aProjectAddsContractsThatAreAskedEachTime`, `entriesFollowTheSharedTableOfCases`).

Cost, which is precision only:

- An edit of code that makes something that is kept, including a constructor, runs all tests of the test tasks that ran
  it at startup, as for every bean of a boot.
- A test that makes a context and leaves it open when its class ends puts the making of it into the boot set if anything
  still reaches the context or what it made (rule 3), a shutdown hook for example. Close it.
- While a window of something that is kept is open, code that runs on other threads is in the boot set too, except that
  of the test and of requests that the window does not wait for ("Other threads during a window" above). A slow lazy
  bean that a background thread creates can therefore add methods that have nothing to do with it, and two recordings of
  such a suite may differ. That can only escalate more.
- An edit of a callback that is not on the list, or of anything that it calls, runs all tests of the test tasks whose
  test classes share a context and ran it. A callback that wraps much code puts all of it into the boot set: a `UserDetailsService`,
  an `AttributeConverter`.
- A callback that is not on the list and returns a publisher or a future that cannot be followed makes the recording
  of a project with a shared context uncertain, which is a full run each time (rule 6): a
  `ReactiveHealthIndicator`, a `GatewayFilter`. The reason names the callback. If
  its library asks each time and keeps nothing, the contract belongs into `policy.perCallCallbacks` (above). The
  same holds for a singleton that is itself a publisher or such a future, for
  example a `FluxMessageChannel`; there is no setting for that.
- A project with a context in a static field, or with an application that a test starts and leaves open, has every
  later test class as a context user, so the callbacks of all of them are in the boot set
  (`aBeanFactoryThatATestLeavesMakesTheLaterTestClassesItsUsers`). The recorder names the cost: when such a container
  is kept, it writes a line to the standard error stream of the test JVM that names the test class that left it and the
  class of the object that is still reached (`aTestClassThatRunsWhileAKeptContainerLivesUsesIt`), after it has
  left the lock of the recorder (`theNoteAboutAContainerThatIsLeftIsWrittenWithoutTheLockOfTheRecorder`; the note
  about a shard that cannot be written does the same). At the end of the test plan, one more line says how many classes of
  that JVM are in the boot set, what put the most of them there, and how many test classes count as users because of which
  container (**New**, `theEndOfTheTestPlanNamesWhatPutClassesIntoTheBootSet`). Neither is in the shard. Destroying the
  container in the test, for example with try-with-resources for a context, removes the cost.
- Each test class that leaves a container costs one full garbage collection, before the next test class starts. After
  more than 10 of them, or 5 seconds, the line at the end of the test plan has their number and their time
  (`theEndOfTheTestPlanNamesTheCostOfManyCollections`). The recorder asks at that fixed point, so the result does not
  depend on when the collector runs by itself. What only a soft reference reaches is kept or not as the JVM decides, by
  the free memory: there, two recordings of one suite can differ.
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
- An object of a library that a left container made without any code of the project in its windows, and that code of the
  project changed in the window of another container of the group, for example a listener of the refresh.
- An object that outlives a container that was left, and that none of its windows returned: what a test took out of a
  bean (`context.getBean(Bar.class).getFoo()` in a static field), a bean that is made for every caller, or what the code
  of a bean put into a static field on its own. If nothing reaches the container, a container that belongs to it, or
  what they returned, the container counts as destroyed, and later test classes that use the object do not show what
  made it. It is the same with a container that a test destroys, and with any object that a test class leaves in a
  static field.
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
  the interface of the library does not lead there by itself. With `policy.bodyChanges = 'recorded'` (section 8) the
  graph does not decide about a changed method body, so for that change nothing is left. A cache through `@Cacheable` is seen, since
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
- A test task that reads what another test task wrote (a generated file, a shared database) is not modeled: a startup
  change that alters that state runs only the task that ran the startup code.
- Not tested: a Grails command object evaluates its `constraints` closure once and keeps the result in a static field.
  The closure is a class that the command class creates, so the graph leads from it to every test that uses the command
  class; no fixture shows that yet. With `policy.bodyChanges = 'recorded'` (section 8), a changed closure still selects
  every test that ran the command class, because the two count together. A changed body of another class that the
  closure calls does not.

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

- Recorder: instruments these classes (`*_gsp` and `gsp_*` with that code source, and their nested classes). A precompiled
  `gsp_*` class that is in no class directory of the project is one of a library if it comes from an archive that can be
  read, that has classes in packages, at least one of which is no class of the project, none with the very bytes of a class file of the
  project, and that is no packaged application (`BOOT-INF/classes`, `WEB-INF/classes`). An application may so replace a
  class of a plugin (`aLibraryStaysOneIfTheProjectReplacesAClassOfIt`) (**Changed**: Grails loads all pages of a plugin, and each of them
  failed the merge). It never changes with the project, so it is not recorded
  (`aPrecompiledPageOfALibraryIsNoPageOfTheProject`). From anywhere else, also from a jar of the project, it is recorded
  as before, and the merge fails if it belongs to no declared file
  (`aPrecompiledPageThatMayBelongToTheProjectIsRecorded`).
- Merger: translates each such name to the precompiled class of the declared `.gsp` file (edge kind `gsp-class`), so that a baseline
  contains no machine paths. A page class that matches no declared file fails the merge, except inline test templates
  (`test_<millis>`).
- Selector: a page class (source of a `gsp-class` edge) is judged only through its file and the boot view rule. Rules 1 to 6 of
  section 6 do not apply to it, nor do its digests. The boot view rule needs a boot method of the page itself (section 6). The walk crosses `gsp-class` edges in both directions.
- `route:grails-artefacts -> class:X`, kind `name`, marks artefacts that Grails finds by convention: an added or deleted `X` is
  `DISCOVERABLE_CLASS` even if other classes refer to it.
- Links between classes and pages (**Changed**, a page or service of a large application reached nearly every test):
  - A string constant of a class names the page that has exactly this name.
  - It also counts as the start of longer names, whether or not a page has exactly this name, if it has a slash and the
    code continues the constant (a part of a GString or of a concatenation in Java), if it ends with a slash, or if it
    contains `grails-app/views` and does not end with `.gsp`. In a controller and in a class that renders or reads pages
    itself (an argument `view` or `template`, a bean `groovyPage*`, a type of the page libraries, a string with `.gsp` or
    `grails-app/views`) each constant with a slash is a start if no page has exactly this name, or if the class puts
    texts together. A placeholder of a format (`%` or `{`) ends the start.
  - A class puts texts together if it or a class nested in it concatenates strings in Java, calls `plus`, `concat`,
    `<<`, `append`, `insert`, `join`, `format`, or `sprintf` on a text or by a dynamic call of Groovy, or has a GString
    that continues a value. The byte code does not show which constant such a call continues, so in any other class of
    this kind each constant with a slash gives edges of the kind `may-render` to the pages whose names it can begin. The
    selector follows them only for a page that base or head does not have: the recording knows who used the others.
  - `/contact` in a class without any of this is an address and gives no edge, unless a page has exactly this name. A
    constant of only slashes, dots, and spaces names nothing. `grails-app/views/` still stands for every page in every
    class, because a class can get the rest of the path from another one.
  - An interceptor that has such an argument renders views and templates relative to any controller, a tag library only
    templates: Grails 8.0.2 and 9.0.0-M1 include a view of a tag library by its address.
  - A relative name in a page means another file for each controller. The edge of the page is the one for its own
    directory. What it means in another request is an edge of whoever renders the page there: the route
    `controller-views`, the route of a mapping, or the class. An edge of the page would join all controllers.
  - Only code of a page calls tags: tags with their attributes, `${}`, `<% %>`, and the other forms of the page compiler.
    `grid.render(data)` in a script is text. A link to a controller is no edge, `include` is one.
  - A tag of the fields plugin leads to the templates below a directory `_fields` and below that of the controller, with or
    without its namespace, which are the places that the plugin of both versions looks in.
  - A name that Groovy only calls as a method (`invokedynamic`) is no lookup of a bean.

  Why no recorded test is missed: a test that rendered a page has its class in the recording, so a changed or deleted page
  selects it without these edges. They matter for an added page, for a class that reads the text of a page, and for a
  class with new code, which is changed itself. Known limit: an added page whose name is put together only from parts
  that the rules above do not see, for example `"/${directory}/${name}"`, a constant that only
  another class continues, or `'/mail/KIND'.replace('KIND', kind)`, selects only the tests of the controller of its
  directory.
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
  Another version of a project class that a test compiles from a text with Groovy does not refuse the recording either (next
  item).
  Everything else calls `uncertain`, also load-time weaving and other agents that change project classes before the recorder.
  Inline mocks of Mockito change classes after it and need no exception (tested with 5.23.0).
- **Compiled versions (New).** A test of an upgrade compiles the class of an earlier release from a text (class loader
  `GroovyClassLoader$InnerLoader`). Its code is that of no class file, and nothing says which classes of the project the
  text depends on, for example by the type of a field that is only read by reflection. So the recorder does not try to
  tell: the test class is listed in `compilingTests` and runs each time (section 7).
  - Listed are the test classes to which the hits of that moment belong: the open one, and between two test classes both
    neighbors. The methods of a version have ids of their own, so a test class that only runs a version which an earlier one
    left behind is listed too (`whoCompilesAVersionOfAClassOrRunsItIsListed`). What a version runs is no
    hit and no initialization of the class of the project (`whatAVersionRunsIsNoHitOfTheClass`).
  - A test class that finds a class which an earlier one compiled, for example in the cache of a shared class loader, and
    only looks at it by reflection runs no method of it and is not listed: a known gap.
  - The recording is uncertain if the version was defined or ran before the first test class of the JVM or in a window that
    ends up in the boot set, because any test class can use what is made there
    (`aVersionBeforeTheFirstTestClassIsUncertain`, `aVersionAtTheStartOfAContextIsUncertain`).
  - It is uncertain as well if a library can call a method of the loaded bytes and keep the result ("Callbacks" in section 6),
    whatever the class file has. That counts methods which the version inherits, also from versions of its supertypes
    (`aVersionWithACallbackIsUncertain`, `aVersionInheritsWhatOtherVersionsHave`). A supertype that is neither a class of
    the project nor on the class path can declare anything, so every method that returns a value is one then.
  - A nested class that only the version has counts for the class around it. A class whose code is that of its class file
    is a version too if one of its supertypes is.
  - Defining a version takes the lock of `HitStore` and not that of `RecorderState`, like every other class
    (`aVersionIsNotedWithoutTheLockOfTheState`).
  - Other bytes from any other loader are uncertain without a condition. A compiled class with a name that no class file
    of the project has is not seen (`aCompiledClassWithANameThatTheProjectDoesNotHaveIsNotSeen`): a known gap.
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
  recording. Statistics are observed facts: contexts returned by a load, and contexts closed during a load.

```java
public final class TestGateRecorder {
    public static TestGateRecorder current();      // a no-op instance unless recording is enabled
    public boolean enabled();
    public void testStarted(String testClass);     // top-level class; nested calls for the same class are counted
    public void suiteStarted(String suiteClass);   // the same as testStarted, for a class that runs others as its members
    public String initializerStarted(String testClass); // before the class starts; returns the owner for testFinished
    public void testFinished(String testClass);    // also ends a suite, and an initializer with its owner
    public void bootStarted(String contextId);     // ends the running segment first
    public void bootFinished(String contextId);    // the window goes to the boot set; also call it after a failed boot
    public void containerStarted(String container);   // before its first keep window
    public void containerStarted(String container, boolean handedOut); // true: part of a context that a load hands out
    public void containerStarted(String container, boolean handedOut, WeakReference<Object> object); // with the container
    public void containerMade(String container, Object object); // what one of its windows returned
    public void containerDestroyed(String container); // before a test class ended: it served that class only
    public void containerFollows(String container, String other); // shares the fate of the other one; null: kept
    public void keepStarted(String container);     // a window that also stays with the running test classes
    public void keepFinished(String container);
    public void keepContinues(String container);   // one more window, without a thread that could be asked: a future
    public void keepCompleted(String container);   // the end of it, on any thread
    public void keepOthers();                      // what went aside is theirs too: a window returns a future
    public void contextBooted();                   // stats only: a real boot, not a window around a restart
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

While a suite of the JUnit Platform (`@Suite`) runs, the initializers belong to the suite, like all that its members do
(**Changed**: they started the specification as a second test class, and no recording of such a suite was accepted). The
listener marks only a class of the engine `junit-platform-suite` as a suite, and the engines of a test plan run one after
the other, so a specification that starts during a suite is its member. That assumes that the recorder observes every
test plan in the JVM: two plans that it observes at the same time are `uncertain`, and for a plan that it does not
observe see the known limits at the end of this section. An initializer that runs during any other test class is still
an overlap (`anInitializerBelongsToTheRunningSuiteOrToItsClass` and `anInitializerDoesNotHideAnOverlap` of
`RecorderStateTest`; `whatASpecificationDoesInASuiteBelongsToTheSuite` and `aSpecificationRunsInASuiteAndOnItsOwn` of
`EndToEndTest`, with `@Shared` fields, `setupSpec`, and a `@Stepwise` specification).

Hits between two test classes go to both neighbors, or to the boot set if there is no preceding test. Overlapping test
classes (parallel execution in one JVM) call `uncertain`. Members of a suite that run at the same time do not overlap:
all of them are the suite's (`parallelSpecificationsAreUncertainUnlessASuiteRunsThem`).

System properties set by the plugin: `testgate.record=true`, `testgate.shards=<dir>`, `testgate.task=<task path>`,
`testgate.classes=<text file with one absolute project class directory per line>`, and, if the policy names any,
`testgate.perCallCallbacks=<entries of policy.perCallCallbacks with commas between them>` (section 6, "Callbacks").

Shard `worker-<pid>-<seq>.json` (canonical JSON, written at the end of the test plan and on JVM shutdown, atomically):

```json
{
  "schemaVersion": 2,
  "task": ":test",
  "complete": true,
  "uncertain": [],
  "classes": {"com/example/A": "<sha256 of the original class bytes>"},
  "boot":    {"com/example/A": ["<init>()V"]},
  "initialized": ["com/example/A"],
  "tests":   {"com.example.ASpec": ["com/example/A"]},
  "contextTests": ["com.example.ASpec"],
  "compilingTests": [],
  "stats": {"boots": 1, "evictions": 0, "gapFlushes": 0, "millis": 1234}
}
```

After the last test plan has ended with nothing open, the shutdown of the JVM writes nothing more (**Changed**). Spring
closes its contexts in a shutdown hook, and what that does would otherwise mark the last test class as a context user
by chance (`whatHappensAfterTheLastPlanIsNotRecorded`).

`initialized` lists classes whose `<clinit>` ran. A digest that differs from the class file (except pages compiled at
run time), a missing shard, `complete: false`, or a nonempty `uncertain` fails the merge. Two digests of a class also
fail the merge, except across tasks for separately compiled tests (section 4). Each task must report a digest of
its own compiled output, and all its shards must agree. A helper from another source set with no file in the
task's output must have only one possible content. Coverage still takes the union of the hits.
`RepeatedCompilationTest` records the same Spock specification compiled with two Groovy call site settings,
checks that a closure has different bytes, and verifies the clean build, a production edit, an added feature
and a weakened assertion.

The merger (`core.coverage.CoverageMerger`) builds the inventory from the test owners, which must agree with the JUnit
XML (section 9, **Changed**), and requires, per task, that every executed test class is in a shard, that every test
class of a shard has a result, and that there is a shard for each test JVM that the task started (`testJvms`, section 9).
The recorder writes one as soon as a test JVM starts, so a missing one was lost, also if every test was skipped. A directory
of shards that is not there is an empty one, and one that cannot be read fails the merge.
The graph uses version 5, coverage uses version 4 (with `bootMethods` keyed by task path,
and an empty object for a task with none, and with `compilingTests`), and test owners use version 3. A baseline of another version cannot be
read: `BASELINE_INVALID`, with a message that names both versions and the command that records a new one
(`baselineOfTheOldFormatIsRefusedWithTheWayOut`).

The graph records field names in `fields`, `abstractType` from the class flags, and in `concreteShapeDigest` the shape
of an abstract class with only that flag cleared (otherwise null). It records `spockFeatures` from the names in Spock's
`FeatureMetadata`. A `suiteMember` edge records a direct class selection in JUnit Platform `@SelectClasses`
or JUnit 4 `@SuiteClasses`. The inventory records `methods` and `skippedMethods` by reported class, then by method descriptor
or feature name, for example `{"p.ATest": {"price(int)": 2}, "p.ATest$Inner": {"refund()": 1}}`. The numbers are
counts of invocations. Section 9 defines how the plugin identifies the method and checks the XML.

Known limits, to be documented: work of one test that still runs in the background during a later test is credited to the
later test, and mutable state that tests share within a JVM is visible only through the rules above. The recorder does
not observe the test plan of a second launcher that turns off the automatic registration of listeners
(`enableTestExecutionListenerAutoRegistration(false)`). If such a launcher runs a specification of Spock while a suite is
open, the specification is credited to the suite, and an overlap of the two stays hidden. While any other test class is
open, its initializers of `@Shared` fields are reported as an overlap
(`aSpecificationOfALauncherWithoutListenersIsNotNoticedInASuite` of `EndToEndTest`).

## 8. Selection

Order of checks, all collected (do not stop at the first), decision `FULL` if there is any escalation:

| Code | When |
|---|---|
| `KILLSWITCH_ACTIVE` | the kill-switch file exists, also if it cannot be parsed |
| `BASELINE_MISSING`, `BASELINE_INVALID`, `BASELINE_UNSEALED`, `BASELINE_COMMIT_UNAVAILABLE`, `TOOLCHAIN_MISMATCH` | section 5 |
| `POLICY_PATH` | a changed path (old or new name) matches a rule; not for a rule of the core or of an adapter if `policy.ignored` names the file and Git does not track it ("Ignored files" below) |
| `UNMAPPED_FILE` | not ignored, no source file of an unrelated project (section 14), no class of base or head comes from it, and no contributor declared it; or a source of another project that the build does not only compile, or that was deleted (section 14); or a `.gitattributes` file in any directory, which no option ignores (section 5) |
| `UNANALYZABLE_FILE` | a contributor or scanner gave up on it |
| `TEST_WEAKENED` | only with `enforceAppendOnlyTestEdits`: an existing test source changed in a way that is not append-only, was deleted, or was renamed |
| `BOOT_METHOD_CHANGED`, `BOOT_SHAPE_CHANGED`, `BOOT_VIEW_CHANGED`, `BOOT_READS_CLASSES` | section 6 (per test task: escalates to `FULL` only when every non-empty task is affected, a task lacks a `bootMethods` entry, or no participating task matches; otherwise selects all tests of the affected tasks) |
| `FRAMEWORK_CLASS_CHANGED`, `DISCOVERABLE_CLASS`, `INITIALIZER_CHANGED` | section 6 |
| `MODULE_CHANGED` | a `module-info` class was added, was deleted, or has a different digest |
| `NEW_TEST_TASK` | a test task has no inventory in the baseline |
| `TEST_TASK_MISSING` | the baseline has results of a test task that does not take part any more |
| `TEST_DISCOVERY_CHANGED` | `discovery` of a test task changed, a class of its test family changed exclusion status, a task lost a recorded test to another task, recorded class output disappeared without a named source edit, a recorded test source still exists but produced no class, edited or not, or, without the append-only check, a test class no longer runs a class that it ran in the recording |
| `TEST_CLASSPATH_CHANGED` | a file on the class path of a test task that the project does not build has another content, name, or position |
| `UNMAPPED_TEST` | the baseline has results of a test that is not a class of base or head, so nothing can select it |
| `FORCED`, `SHADOW_MODE` | requested; does not affect `naturalDecision`, and neither does `KILLSWITCH_ACTIVE` |

Changed classes are those whose digest differs between base and head, plus added and deleted ones. A changed source file
whose classes all have equal digests (comments, formatting) affects nothing but the classes that read class files
(section 4). A changed GSP file triggers `BOOT_VIEW_CHANGED` for each task where its page ran at boot, and escalates to
`FULL` if every task is affected; without evidence about the page, its references decide (section 6). Selected tests: backwards closure over base
edges, head edges, and `test -> class` edges from coverage, starting at the changed classes, the changed declared files, and
`route:project-classes` if a class or a source file of a class changed (section 4); plus changed and added tests; plus tests of the head graph that
are not in the baseline inventory; plus tests without recorded coverage; plus canaries; plus the
`compilingTests` of the baseline (`COMPILES_PROJECT_CLASS`, **New**), also if nothing changed. These are no reason for `FULL`: like
with canaries, a plan that has nothing else is `SCOPED` with these tests. Deleted tests are not selected. A canary that does not exist is an error.
For a class of which only method bodies changed, and for a changed GSP file, `policy.bodyChanges` can replace the walk
over the static edges, and it shortens the walk from every other change (next paragraphs).

**Changed method bodies (New).** `policy.bodyChanges` is `recorded` or `graph`. With `graph`, a changed body starts the
closure above like every other change. In a large application most classes are connected with most others, so nearly
every change then selects most tests. With `recorded`, the recording decides about such a change: a test that did not
run the class does the same as in the recording until it gets to changed code, and it never does. The default is set in
one place, the conventions of the plugin (`TestGatePlugin.setConventions`); the engine has none and requires the
member. The setting takes no part in the recording, so another value needs no new baseline. `selection.json` has it as
`bodyChanges`, so its digest and the receipt cover it.

A class counts together with its nested classes, closures, and trait helpers, by the name of the top-level class. The
recording decides about it if all of this holds; otherwise its changed classes start the walk that ends at what ran
(below), and the message of a selected test says which condition failed:

1. Every class of the unit that differs exists in base and head, with equal shape, supertypes, and annotations, in the
   same kind of source set, and with an equal static initializer. Classes that the compiler makes for an expression in a
   body belong to that body (**New**): a Groovy closure (by name and superclass) that differs in any way, was added, or
   was deleted, and an anonymous class (a number as the last part of the name) that was added or deleted. No class
   outside of the unit may refer to it, in either graph. Closures may differ in shape because Groovy numbers them through
   the class: a new one gives its name to the next one, with other parameters and captured variables. Whoever calls a
   closure runs code of the closure, so the recording has it. An anonymous class with another shape counts as more than a
   body: it can override a method that it inherited before, and a test that got the object from a static field or an enum
   constant has only the inherited method in its recording. The rules of section 6 apply to these classes as before.
2. None of the rules of section 6 applies to a changed class of the unit. This condition matters when per-task boot
   rules keep unaffected tasks scoped, and with `escalateOnBootSetTouch = false`, where only the context tests are
   selected for such a class.
3. The recording has a trace of the unit: a test ran it, or it has boot methods. Without a trace, no test should be able
   to notice the change, but this is also where a gap of the recorder would show, for example code that only a process
   started by a test runs. So the walk decides.

Then these tests are selected, all with the code `DEPENDENCY_CHANGED`:

- those whose recorded coverage has any class of the unit (`It ran a.B in the recording, and a.B changed.`);
- those of which the test family (section 4) has a direct edge from a class to a class of the unit (`It refers to a.B
  itself`). Reading a static field enters no method, so the recording does not show it;
- those without complete recorded coverage, through the closure over everything: a test class with a skipped test in
  any task. What a skipped test would run is not recorded, and its condition can have another answer now;
- those that can start another process, through the closure over everything (**New**): a class of the recorded coverage
  or of the test family has the edge `class:X -> route:processes` of kind `starts` (below). It is not enough that the
  graph connects the test with such a class, because in a large application it connects nearly every test with one.

Everything else starts a walk over the edges, in the same change set too: changes of shape, added and deleted classes,
changed files and views, unanalyzable files, and `route:project-classes` for the class readers. "The walk ends at what
ran" below says how far it goes. A
changed constant changes the shape of its class and the body of each class with a copy, so the tests that ran a copy are
selected. A changed test source is `TEST_CHANGED` or `TEST_WEAKENED` as before. The kill-switch and shadow mode compare
with `wouldSelect`, which follows this rule.

What the rule assumes, and what it can miss while `graph` selects it:

- **State in the JVM.** Test A runs a class that fills a static field, a cache that the project wrote by hand, or a
  static initializer of another class, and test B reads the result without running that class. The recording credits the
  class to A only. `INITIALIZER_CHANGED` covers the body of the initializer itself, and not what it calls. The recording
  has neither the order of the tests nor what ran inside of an initializer, so nothing in it could select B
  (`stateThatAnotherTestLeftInTheJvmIsSeenByTheGraphOnly`). A is selected. What a framework keeps is in the boot set
  (section 6) and is not affected.
- **Another path than in the recording**, without a change of the project: the clock, random values, the environment, a
  data source outside of the repository, or another order of the tests, which decides who runs a lazy initialization.
- **Work in the background** that the recorder credits to another test class (section 7).
- **Code in another process**, if another test ran the same class in the JVM of the tests, and the start of the process is
  not recognized or belongs to no test: another launcher, a container, a process that a shared context starts or that an
  earlier test left running. Such tests belong into `policy.canaries`, or the project needs `graph`.

**Changed pages (New).** `recorded` also decides about a changed GSP file (`RecordedUse.pageOf`) if all of this holds;
otherwise the file starts the walk that ends at what ran (below):

1. The file has the same precompiled page class in base and head (kind `gsp-class`) and is analyzable in both. So an
   added, deleted, or renamed page and every template of another engine follow the edges.
2. A test has the page class, or a nested class of it, in its recording, and the page has no boot method, except that
   `<clinit>()V` as the only one of the page class does not count (section 6, GSP files). The policy rule for layouts
   escalates as before, and the rule for boot views applies per task (section 6).
3. The recording can show who read the file as text (`PageReaders`). Each class with an edge of kind `reads` to the file is
   a test class or was run by a test, and neither these classes, nor those that inherit from them, nor those that refer to
   one of these directly, have a boot method. They count together with their nested classes.
4. The other edges of the file node are equal in base and head: pages, layouts, tag libraries, and controllers.
   Strictly, only a test that ran the page could get to a new one. The condition is a margin, not a proven need.

Then these tests are selected:

- those that ran the page (`It rendered <file> in the recording, which changed.`)
- those of which the test family has a direct edge to the file (`It refers to <file> itself`; an edge of kind `may-render`
  does not count)
- those that ran a class of condition 3 (`It ran <class> in the recording, which can read <file> as text`). The references
  count because nothing of a class that only holds the path runs when another class reads that field.
- through the closure, those with an incomplete recording or with the start of another process, as for classes

Known limits: a class that keeps the text of a page in a static field or a cache is state in the JVM, as above. A test that
gets the path through more than one field, each in another class, is seen only if it ran one of the classes that condition 3
names. The closure of an incomplete recording has no edges of kind `may-render` for a page that base and head have, so a
page that only a skipped test or another process renders, and whose name is only put together there, does not select that test.

Why the recording can decide: in Grails 8.0.2, 8.1.1, and 9.0.0-M1, `GroovyPageWritable.doWriteTo` has the only call of
`GroovyPage.run()` in the page libraries of Grails (read from their bytecode), and each rendering goes through it. What Grails
caches is the class of a page, so a later test enters `run()` again. Templates and layouts have page classes of their own,
and closures of the body are nested classes. Static text is not in the class, but only `run()` writes it, so the file counts and not
the digest of the class. What it can miss is the list above: output that a cache keeps (a cache tag of a plugin, a hand-written
cache), a page that a server in another process renders without a recognized start, and requests that end after their test.

Checked against recorded results in the same way as the classes: of the `SCOPED` mutants that edit a page, the 30 generated ones
(revision `f8395c1`, two lanes) and the 10 of the catalog (revision `4e747ee`, two lanes) lose no test that failed in the
complete run. That is no run of the proof with this rule. No mutant has a test that gets a page from a cache.

**The walk ends at what ran (New).** With `recorded`, this holds for every change that the two rules above do not
decide, for the tests with a complete recording that start no process (`RecordedWalk`). A test does the same as in the
recording until it runs something that touches the change: the changed code itself, or something with an edge to it. If the
recorder saw that run at all, each test that gets there has it in its recording. So the walk against the edges goes no
further from there and takes the tests that ran it. The other tests keep the closure over everything, and what the
walk finds is always a part of that closure. The rules for full runs do not depend on this walk, with one exception (rule 9).

The argument holds for what runs. Code can also see a class without running it: through a member that another class
inherits, or by reflection. So there are two walks. The one for **bodies** starts at a unit of which only method bodies
changed (condition 1 above) and that has no trace or ran at boot, and at a file that exists on both sides. The one for
**structure** starts at everything else: units with another shape, and classes and files that are new or gone.

1. The changed nodes are always expanded, with a trace or without one. So are the classes that can read a changed file as text
   and their subclasses (`PageReaders`): they may only hold its path. In the walk for structure, so are all classes that inherit
   from a changed one or carry it as an annotation, over any number of steps and through classes with a trace: they behave
   differently without a difference in their own code. The same holds for the other classes of the unit of each of
   these and, if a `package-info` changed, for the classes of its package: code can name one of them only to read the
   annotation of the class around it or of the package.
2. At any other class or page with a trace the walk ends. A trace is one of the class itself, by a test or at the start of a
   shared context; that of a class around it or in it does not count. Interfaces and annotations never end a walk, because
   abstract methods, constants, and annotations leave no trace. Records and enums do not end the walk for structure, because
   they are often read by reflection. For a page, a test must have rendered it, or it did more at a start than
   `<clinit>()V`. A walk goes through everything else: dispatch nodes, routes, bean names, tags, and classes without a trace.
3. The tests that ran a class of a changed unit, rendered a changed page, or refer to such a unit directly are always
   selected, also if the closure over everything does not have them: no edge leads from a class to a subclass in it, for
   example. Where the walk ends, selected are the tests that ran a class of the unit, those with an edge of kind `test` to the class where the walk ended,
   and those of which the test family refers to the unit directly. A mock, a class literal, and the read of a field run
   nothing of the class.
4. If the unit has boot methods, the context tests are selected too, as far as the closure over everything has them. This
   holds for every class with a trace that the walk gets to, also for one that does not end it, such as an interface with a
   static method or a nested class of the changed one.
5. If the class where the walk ended has a static initializer, another test may have run it. Then the tests that ran a class
   with a direct edge to it are selected, and the context tests if such a class ran at a start. From such a class without a
   trace the walk goes on. An initializer that holds only constants of the Groovy compiler does not count, and neither does
   that of a Grails artefact: each of them has one, for its logger.
6. The walk for bodies does not follow the edge from `dispatch:S` to a changed class C, or to one that can read a changed
   file, if C has a trace, is no interface, and its unit has no boot method: whoever has an object of C ran its constructor.
   The walk for structure follows every such edge, also to new classes of a test source set. The permitted subclasses of a
   sealed type, the types of service providers, and a class that is found by a convention for its name are seen without an
   object.
7. A test that looks at the members of types by reflection gets the closure over everything from all changed classes, also if only
   bodies changed, because the compiler makes methods for lambdas and fields for literals. A unit counts for that only if reflection can show
   a difference (**Changed**): if only bodies changed and `memberDigest` in the graph is the same for each class of the unit, it does not.
   That digest has all fields and methods without their bodies, also the private ones and those of the compiler. New and changed closures
   and new and removed anonymous classes count only for a test that also ran a class that lists nested classes (`getNestMembers`,
   `getDeclaredClasses`, an edge of kind `inspects` to `route:nested-types`). The members of a closure in an annotation are part of the
   digest of the annotated class, because the annotation gives its class to everyone (`reflectionSeesTheMembersOfAClosureInAnAnnotation`): whoever else has such an object ran
   the code around it, which the recording shows (`reflectionSeesNothingNewIfTheMembersAreTheSame`). The mark is on a class that it ran, or one of its test family, has an edge of kind `inspects` to `route:types`
   (`TypeInspectors`). That is a call of `getDeclaredFields`, `getFields`, `getDeclaredMethods`, `getMethods`,
   `getRecordComponents`, or `getPermittedSubclasses` of `Class`, in Groovy also one without the type of the receiver and the
   properties `declaredFields`, `declaredMethods`, `recordComponents`, and `permittedSubclasses`; one of these names as a
   text, as in a method pointer or a spread call; or a reference to
   `java.beans.Introspector`, `RecordComponent`, or one of the generators of schemas in the list. No class of the two
   fixture applications has the mark, so the compilers write no such call there.
8. Unanalyzable files and `route:project-classes` keep the closure over everything, for all tests.
9. The walk from changed files to what ran at boot (section 6) does not end at classes with a trace. It only leaves out an
   edge from `dispatch:S` to a class of a test source set if nothing of its unit ran at boot and either the class has a trace,
   or its test is not in the base graph and the class is the test itself, a `@Nested` class, or an anonymous or local class
   of these. No shared context can have such an object. A class of the application keeps the edge.
10. If only some test tasks run completely because of their startup code (section 6), the tests of the other tasks get more
   than for an ordinary change, because without the difference between tasks all of them would run. Static state is
   followed over any number of steps (`RecordedWalk.followState`): a class with a static initializer counts as in rule 5
   if a test of the other tasks ran the changed class, that class, and every class of a path between them. Interfaces
   and nodes that are no class are always possible steps, and so is a class that inherits from the step before, and artefacts are left out as in
   rule 5. This holds for the changed classes to which a rule for startup code applies, and for every changed class if
   `BOOT_READS_CLASSES` applies. Not covered: a value that one test made with the change, and that the initializer of a second class read
   in another test, and a path through a class that ran nowhere and that code only looks at by reflection.
   The text of a page is no such state (**Changed**): the recording decides about it for the tests of the other tasks as if the
   tasks that run completely did not exist. It has to be a page that the start of no context of the other tasks rendered or
   could read as text, and then it is no reason for their context tests either
   (`pageThatRanAtTheBootOfOneTaskSelectsInOthersOnlyWhatRenderedIt`).

The message says what the test did, for example `It ran a.X in the recording, which depends on a.Y, and a.Y changed. More
than method bodies changed in it.`, and `path` leads from the change to the class where the walk ended, and to the test.

What this can miss, in addition to the list for changed bodies:

- **State in the JVM.** Rule 5 follows one step from a static initializer (rule 10: any number for startup code), and none for an artefact
  (`staticStateOfAGrailsArtefactIsSeenByTheGraphOnly`), a static field that a method fills, or an object that is passed on.
- **Reflection over several ordinary classes** that rule 7 does not recognize: inside of a library that is not in the list,
  such as a mapper that describes types, through the meta class of Groovy, or with a name that is put together. A changed member of a class that only the
  field of another class with a trace connects with the test is then not seen.
- **An inherited static method at the start of a context.** If a bean method calls `Outer.code()`, which `Outer` inherits,
  and `Outer` gets a method of its own with that name, nothing in the bean method changes. A test that uses the bean without
  any connection to its factory is then missed, with `graph` too.
- **Objects without a constructor call**, for example from Java serialization, if only bodies changed and the test runs nothing
  else of the class.

Tests: `BodyChangeReachTest` has the cases that a plain form of this rule loses, with compiled classes: a new default
method and a new static method above a class that ran, records and ordinary classes around the changed one, a sealed type, a
static initializer, and a new class that is found by its name. `ImpactSelectorTest` has one for each rule, from
`walkEndsAtTheFirstClassThatRanInTheRecording` on.

Checked against recorded results: `ImpactSelector` itself ran on the four baselines of the proof with a changed graph for each
of the 572 `SCOPED` generated mutants (revision `f8395c1`, two applications, two lanes), once with other bodies and once with
another shape of all classes of the file, and with the users of the two classes with constants. No test that failed in
the complete run was missing. In both lanes the walk for structure selected 394 tests instead of 469 for the Grails application, and
1,337 instead of 1,359 for the Spring Boot application, where most tests use a context. That is no run of the proof with this rule.

**Starts of processes (New).** The edge of kind `starts` comes from a class that names one of these types in the way that
section 4 describes for class readers (a typed reference, or a string that is as a whole its name): `ProcessBuilder`,
`Process`, `ProcessGroovyMethods` of Groovy, the packages `org/apache/commons/exec/`, `org/zeroturnaround/exec/`,
`com/zaxxer/nuprocess/`, `com/pty4j/`, `org/codehaus/plexus/util/cli/`, `org/apache/maven/shared/invoker/`,
`org/apache/maven/shared/verifier/`, `org/gradle/testkit/runner/`, and `org/gradle/tooling/`, `org/apache/maven/it/Verifier`,
`Java`, `ExecTask`, and `Execute` of `org/apache/tools/ant/taskdefs/`, and `AntBuilder` of Groovy (**Changed**: it makes these tasks itself); or that calls `Runtime.exec`, also by name.
Dynamic Groovy names no type for `'ls'.execute()`. With `invokedynamic` the descriptor of the call decides: the name is
`execute`, `toProcessBuilder`, or `pipeline`, the receiver is a string, an array, a list, of unknown type, or of a type
that these also have (`CharSequence`, `Comparable`, `Serializable`, `Cloneable`, `Iterable`, any type of `java.util`,
because a `LinkedList` is a `Deque` too), and there is no argument, one that can be a map, or two. For `exec` the
receiver is `Runtime`, a closure, which passes the call on, or of unknown type. A receiver with any other static type,
such as a typed `Sql`, does not count, and neither does a class of the project that extends a list. Where the call has no
type, the code of the method gives one (**Changed**, `Operands`): the declared type of the variable, parameter, or field, a text, a created object (also one that a dynamic call creates), or
a cast. A single argument counts if it can be a map, a list, or an array of objects, because Groovy spreads a list that
holds the environment and the directory. Two arguments count only if they can be an environment and a directory. A receiver of unknown type that is read from a variable or
a property with a name that ends in `sql`, `statement`, or `stmt` (`execute`) or that is `js` (`exec`, the browser of Geb) does not count: that is a
decision by the name, so a command in a variable `sql` is not seen. `exec` without an argument does not count, because every `Runtime.exec` has one, and
neither does a call of a method of the superclass. Of 6,172 Groovy classes in the libraries
of Grails 8.1.1, Geb, and Spock, 40 have the mark, three of them because of `exec`. Classic call sites, which Grails
uses by default, show less, and the same rule applies to what they show (**Changed**: every call of such a name counted,
also `service.execute(a, b, c)`): the number of arguments, the declared type of a field that is the receiver, and an
argument that is a text or a closure (now with `Operands`, too). A call of the object's own method counts only in a closure. A method whose call
sites do not nest as the compiler writes them counts. So does a string with such a name in a method of a Groovy class
that also calls or finds something by its name (`invokeMethod`, a method pointer, the spread operator, reflection). Spock passes the
name of a method as a text too (**Changed**, `SpockNames`): a condition that is a call, or that has one in it, is judged by its receiver and
the number of its arguments like any other dynamic call, so `expect: command.execute()` counts and `js.exec('x') == 1` does not. Before, the first
one had no mark. The name in an interaction (`1 * service.execute(_)`) calls nothing, and neither does the question
of Geb whether a method in `waitFor { js.exec('x') }` has a result, which it asks before the call (`conditionsOfSpockAreJudgedByTheirReceiver`, with
the compiler plugin of Spock 2.5 and a stand-in for Geb). A
string alone does not count, and neither does an element of an array, a list, or a map (**Changed**: the action
`execute` of a URL mapping marked the mapping, and every test that ran it kept the complete closure). A name that comes
from a constant of the class or that the code puts together is not seen. A wrong mark only costs precision. The node
`route:processes` never counts as changed, so the edges do not affect any walk. They are ordinary edges, so the format
of the graph is the same. A graph that was recorded before this change has none, and then those of the head graph count.
Tested with the real JDK and Groovy classes and with stand-ins of the library types, not with the real libraries.

`graph` finds the cases of the list above only if typed references lead from the test to the changed class, so it is no proof either.
`testGateExplain` with a file and a test says when a change of bodies alone, or any change, would not select a
connected test, and with a file alone which tests such changes select. It does not know the rules for full runs.

Checked against recorded results: the changed classes of the 78 `SCOPED` mutants of the catalog that edit a class
(revision `4e747ee`, two applications, two lanes) and of the 530 generated ones (revision `f8395c1`) were compared with
the baselines of the proof by a script that repeats this rule. It takes every generated change for a change of bodies,
which can only select less, and the users of the two classes with constants were named by hand. No test that failed in
the complete run was missing. That is no run of the proof with this rule, and no mutant depends on state that a test
leaves in the JVM.

**Skipped classes (Changed).** A test class whose tests were all skipped in the baseline ran no code, so its coverage
cannot tell which change lets the tests run. It is selected whenever any file differs from the baseline (reason
`NO_COVERAGE`). If its tests are skipped again, that costs nothing. A class in which only some tests were skipped is
selected through what the others and its conditions ran; what a skipped test alone would have run is not known. So
`policy.bodyChanges = 'recorded'` does not narrow the selection of such a class.

**The summary (Changed).** `selection.json` has every reason, and the decision, `verify`, and the kill-switch use only
that. The summary on stdout has one line for each reason that says something of its own, up to five, and then the
number of the other lines. It leaves out an `UNMAPPED_FILE` that says that nothing is known about a file if the same
file has a `POLICY_PATH`; the other messages of `UNMAPPED_FILE` (`.gitattributes`, a deleted source with classes)
stay. Reasons with `BOOT_VIEW_CHANGED` for classes with the same top-level class and otherwise the same message are one
line, which says how many closures and nested classes it stands for. `TEST_WEAKENED` names the file in its message.

**Edited tests (Changed).** `enforceAppendOnlyTestEdits` is `false` by default. The check below runs either way, and
`editedTests` of `selection.json` has every source that fails it, with the reason. Without the option such an edit is
no escalation: it selects the tests that it can affect, the plan prints a warning with the files, and `verify` puts one
into its notices and so into the receipt. A full run cannot tell a weakened test from another one, so it adds cost and
no protection. With the option the edit is `TEST_WEAKENED`, and there is no warning. Where this document says that
such an edit is `TEST_WEAKENED`, it means a build with the option.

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
name in an unedited test. An existing test source that Git does not track has no earlier text to compare with:
section 5, "Test sources that Git does not track".

**Ignored files (Changed).** `policy.ignored` has globs of files that need no model: a changed file that matches is
no `UNMAPPED_FILE`. For a file of a source or resource directory that the checked-out commit does not contain (a
local setting, or a file that the build writes), it also leaves out every rule of the core and of the adapters
(**Changed**: such a file stayed `POLICY_PATH`, so a generated file below `META-INF` made every plan `FULL` and no
option helped). Nothing tells such a file apart from one that tests depend on, so the build configuration decides,
and only by naming it. The check includes deleted paths from the baseline inventory. For a file of the checked-out
commit or a deletion reported by Git a rule still applies, and the message says that `policy.ignored`
does not reach it; `policy.disabledRules` turns a whole rule off. `alwaysFullRun`, `sourceReadingTests`, the model
of the graph, `UNANALYZABLE_FILE`, and the rule for `.gitattributes` are untouched. The plan shows what was left out:
`selection.json` has `ignoredChanges`, the sorted changed files that `policy.ignored` names and that are no reason
for a complete run because of it (a file that is the subject of an escalation after all is not among them), together with
the source files of unrelated projects (**New**, section 14), and the
summary names up to five of each kind. Tested: a generated file below `META-INF` that Git ignores is `POLICY_PATH` with
the advice, `SCOPED` once it is named, and `FULL` again if `alwaysFullRun` names it too; a committed file below
`META-INF` stays `POLICY_PATH` with `**/META-INF/**` in `policy.ignored`.

Ignored files by default: `**/*.md`, `**/*.adoc`, `LICENSE`, `NOTICE`, `.gitignore`, `.editorconfig`, unless
they occur in the baseline or current source inventory, including external resource directories.
A `.gitattributes` file is not ignored and cannot be
(**Changed**, section 5, "Attributes"). `sourceReadingTests` are evaluated before that, and so
are edges of kind `reads`: the scanner adds `class:T -> file:<path>` if a test class has a string constant that ends with the
name of an ignored kind of file (`README.md`, `LICENSE`) for each such file in the repository. Default core rules: Gradle files, `gradle/**`, `buildSrc/**`,
`build-logic/**`, lock files, `gradle.properties`, `**/META-INF/**`, and `.test-gate/**`. Exactly the configured baseline files, kill-switch, and
audit log paths are exempt from every rule, tracked or not; a similar name is not enough.

`sourceReadingTests`: test class to globs; a changed path that matches selects the test, in addition to everything else.

**Globs (Changed).** A glob is a path relative to the repository root with forward slashes. `*` stays within a segment,
`**` crosses segments, everything else is literal and case-sensitive. Rejected as the configuration error of its
option: an empty or blank pattern, a leading or trailing slash, `//`, white space at the beginning or the end, a
segment that is `.` or `..` (paths of the repository are in their normal form, so such a pattern would silently match
nothing), and the characters `?`, `{`, `}`, `[`, `]`, `\`, and `!`. A character outside of the basic plane (a pair
of surrogates in Java) is one literal character (**Changed**: its two halves were quoted apart, and the pattern
matched nothing). `docs/glob-cases.json` lists accepted and rejected
patterns; the engine is tested against it, and so is the plugin, so that both decide the same.

**Shadow check (Changed).** The kill-switch trips when a complete run has a failing test outside `wouldSelect` and
`naturalDecision` is `SCOPED`. If the selector itself said `FULL`, it did not miss anything. After `MISSED_FAILURE` the
failure of `testGateVerify` names the kill-switch file, if it exists, and `testGateClearKillSwitch` (**New**). The
line about `testGateExplain` follows only after `TEST_NOT_EXECUTED` and after a `TEST_FAILED` that is no missed
failure (**Changed**: it followed every failure, where the selection of a test often was not the question).

## 9. Engine command line

`Main <command> --request <file.json>`; exit code 0 success, 2 gate failed (reasons on stderr), 3 usage or internal error,
4 configuration error. The plugin treats every code except 0 as a failure of the gate, and what the engine wrote to stderr is
the text of the failing task. Every request has
`"schemaVersion": 1` and, except `clear-killswitch`, `"project"`: the fields of `ProjectLayout` with string paths. Absent
optional inputs are `null`. All members are required.

| Command | Further request members | Writes |
|---|---|---|
| `graph` | `gateFiles` [paths], `output` | `graph.json` |
| `plan` | `mode` (`preflight`, `shadow`, `authoritative`), `forceFull`, `baseRef`, `headGraph`, `baseline` {`coverage`, `graph`, `receipt`, `requireSealed`}, `otherGateFiles` [paths], `toolchain` {string map}, `testTasks` {task: {`discovery` {string map}, `excluded` [classes], `classpath` [entries, see section 10]}}, `candidates` {task: [class files]} (what each task looks at, **Changed**), `testClasspath` {task: [paths]} (optional, section 6 rule 3), `policy` {`alwaysFullRun` [globs], `disabledRules` [ids], `ignored` [globs], `escalateOnBootSetTouch`, `bodyChanges` (`recorded` or `graph`, section 8), `enforceAppendOnlyTestEdits`, `canaries` [classes], `sourceReadingTests` {class: [globs]}, optional `perCallCallbacks` [strings]}, `killSwitch`, `auditLog`, `output`, optional `summary` (path) and `appendStepSummary` (boolean), optional `dependencySourceDirs`, `unrelatedSourceDirs`, and `notFollowedDirs` [paths] (section 14, **New**) | `selection.json`, optional `summary.md` (and appends to `GITHUB_STEP_SUMMARY` when `appendStepSummary` is true), summary on stdout |
| `plan` with the optional `startRun` {`directory`} | the same | also `plan.json` in the directory, before `output` (section 13) |
| `plan` with the optional `repeatRun` (directory) | the same; the kill-switch is the one of `plan.json` there | `selection.json` |
| `merge` | `headGraph`, `gateFiles` [paths], `shards` (directory), `junitXml` {task: directory}, `testOwners` {task: file}, `recordingId`, optional recording `policy` (below), `executions` {task: file}, `testTasks` as in `plan`, `candidates` {task: [class files]} (what each task looked at before the tests), `toolchain`, `outputCoverage`, `outputGraph`, `outputReceipt` | the baseline |
| `merge` with the optional `part` {`recordingId`, `tests` {task: [classes] or `"*"`}, `output`} | the same without `outputGraph` and `outputReceipt` | one part of a split recording: `outputCoverage` and the receipt `part.output` (section 12) |
| `list-tests` | `headGraph`, `gateFiles` [paths], `testTasks` as in `plan`, `output` | `tests.json` (section 12) |
| `start-part` | `headGraph`, `gateFiles` [paths], `testTasks` as in `plan`, `part` (the part file), `output` | what a part has of each task: {`recordingId`, `tests` {task: {`all`, `given` [classes], `others` [classes]}}} |
| `start-part` with the optional `run` {`directory`, `attemptId`, `candidates` {task: [class files]}, `toolchain`, optional recording `policy`, `killSwitch`, `auditLog`, `otherGateFiles` [paths]} | the same | the same with `exact` (whether nothing else may run), and the file of a started try in the directory (section 13) |
| `finish-part` | `headGraph`, `gateFiles` [paths], `killSwitch`, `auditLog`, `otherGateFiles` [paths], `toolchain`, optional recording `policy` (below), `junitXml` {task: directory}, `testOwners` {task: file}, `executions` {task: file}, `directory`, `attemptId`, `tests` {task: [classes] or `"*"`} | the file of the finished try. Exit code 2 also if a test failed, after the file is written |
| `verify-parts` | those of `verify` without `junitXml`, `testOwners`, and `executions`; `testTasks` as in `plan`, `candidates` {task: [class files]}, `run` {`directory`, `id`, `unfinished` [ids]} | `receipt.json` (type `RUN`), optional `summary.md` (and appends to `GITHUB_STEP_SUMMARY` when `appendStepSummary` is true), maybe the kill-switch, and the original plan in the place of `selection` |
| `merge-parts` | `headGraph`, `gateFiles` [paths], `tests` (`tests.json`), `parts` (directory), `testTasks` as in `plan`, `candidates` {task: [class files]}, `failWithoutTests` {task: the setting that makes Gradle fail it}, optional recording `policy` (below), `toolchain`, `outputCoverage`, `outputGraph`, `outputReceipt` | the baseline |
| `verify` | `selection`, `headGraph`, `baselineGraph`, `baselineCoverage`, optional recording `policy` (below), `junitXml` {task: directory}, `testOwners` {task: file}, `executions` {task: file}, `toolchain`, `killSwitch`, `auditLog`, `otherGateFiles` [paths], `tripOnMissedFailure`, `infrastructureFailures` [classes], `output`, optional `summary` (path) and `appendStepSummary` (boolean) | `receipt.json` (type `RUN`), optional `summary.md` (and appends to `GITHUB_STEP_SUMMARY` when `appendStepSummary` is true), maybe the kill-switch |
| `check-receipt` | `receipt`, `selection`, `requireSealed`, `head`, `allowDirty`, `modes` [modes]; `project` is the project that the receipt must be for | nothing; verdict on stdout or stderr |
| `explain` | `headGraph`, `baseline`, `file`, `test` | explanation on stdout; a source file of a class also reaches the tests that read class files, shown as `file:... -> route:project-classes -> ...` |
| `clear-killswitch` | `killSwitch`, `reason`, `auditLog` | removes the switch, appends to the audit log |

`gateFiles` are the configured baseline coverage, graph, and receipt, the kill-switch, and its audit log, of all projects of the
build that have a gate. Exactly these files do not make the working tree dirty; the engine knows no default paths.
`otherGateFiles` are those of the other projects. They are no change of this one.

**Recording policy (Changed).** `policy.perCallCallbacks` is an optional array of strings, empty by default.
Each entry is the binary name of a type followed by a dot and a method name or a single `*`, for example
`a.b.Type.method` or `a.b.Type.*`. Each name segment must be a Java identifier. A nested type uses `$`.
No other wildcard, whitespace, descriptor, or comma is allowed. A method name covers all overloads.
The build sends the same array in the policy of `plan` and in the optional `policy` object of `merge` and
`verify`, where this is its only member. It also passes the entries to the recorder during collection.
The declaration means that callers invoke the callback each time and keep no result for another test.
Only the recorder acts on it. The engine checks the syntax and cannot tell whether the declaration is true.

**One rule for the names (Changed).** The engine, the plugin, and the recorder each read the entries, and none
may take what another one refuses. An entry is split at its last dot. The part before it is split at every dot,
and each of these segments and the method name is an identifier: its first code point can start a Java
identifier, every other one can be part of one, and it is no keyword of Java 21 and none of `true`, `false`,
and `null` (`a.b.Type.default` and `a.class.Type.m` are refused, `a.b.Type.record` is not). A character
outside of the basic plane is one code point, and half of one is refused. No character of the entry may be
one that an identifier ignores (a zero width space, a soft hyphen), because such a name reads like
another one. Nothing is trimmed. [`callback-cases.json`](callback-cases.json) lists entries that are
accepted and entries that are rejected, and the tests of the engine (`RecordingPolicy`), of the plugin
(`RecordingOptions`), and of the recorder (`Callbacks`) run their check against that table. Known limit: which
letters there are is asked of the JVM that checks, so a letter of a newer Unicode version than that of one of
the three JVMs is refused there, which fails the run or the recording.

The engine adds the digest of the recording policy to the toolchain map that the baseline, plan and receipt
already bind. The reserved key `policy.perCallCallbacks` has the SHA-256 of the canonical JSON array of the
distinct entries in Java string order, including its final line feed. The engine omits the key for an empty
set, so older requests and recordings mean the empty set. A different set from the baseline gives
`TOOLCHAIN_MISMATCH` and a complete run. A different set at verification gives `TOOLCHAIN_CHANGED`.
A build sends the entries, never the reserved key: a toolchain that has it is the configuration error
`policy.perCallCallbacks` too. A malformed entry is a configuration error (exit 4) that names
`policy.perCallCallbacks` and the entry, in `plan`, `merge`, and `verify` alike, and leaves no plan.

`merge` compares the execution markers with `recordingId`, so that a skipped task cannot stand for an empty one. A task
without a marker counts as an empty one only if `candidates` has no class file of it: what is on the disk after the tests
does not count, because a test can delete it. `junitXml`, `testOwners`, `executions`, `candidates`, and the project must have
the tasks of `testTasks`, no more and no less, and a task without candidates must have no test in the graph that its
patterns let through. Otherwise the request is an error (exit 3), because nobody would ask for the results of that task.
`merge-parts` checks its `candidates` in the same way, and in `failWithoutTests` it knows only
`filter.failOnNoMatchingTests` and `failOnNoDiscoveredTests` (section 12, rule 7). The setups in `testTasks` are those from before the first test task ran. The directories in `junitXml`, for `merge` and for
`verify`, are those of the gate with the copies of the reports of each task (**Changed**, section 10), not the
directories that the tasks write to.

`selection.json` contains the content digest of every changed file (`null` if deleted) and the SHA-256 of `headGraph`, and a
unique `planId`. `verify` recomputes them and fails on any difference: a receipt must describe the sources that were tested.
It also needs the execution marker of each `Test` task in `tasksToFinish` (`"executions": {task: file}` in the request; the file
holds the `planId`), so that reports of an earlier run cannot be used. The receipt names the digest of the change set.
The plan also names the seal that it was made with, and `verify` fails with `SEAL_CHANGED` if it runs with another
key, with a key where the plan had none, or without the key of the plan (**Changed**, section 5, "Key").

**Tasks that must finish (Changed).** The plan has `tasksToFinish`: the tasks that have a class file to run, by the `candidates` of the
`plan` request. With `FULL` that is each task with any candidate, also one in which the graph knows no test: only the marker shows
that no other test engine found one. With `SCOPED` it is each task with a candidate that is a selected class, or whose name says that it
is nested in one. `notLookedAt` maps a task to its selected classes without such a candidate. A listed task without a marker is
`TASK_NOT_EXECUTED`, for example after a `StopExecutionException` of a `doFirst` action. `verify` does not look at the class files
again, so what changes after the plan hides no task. `selection.json` has a new `schemaVersion` for this (3 since `editedTests`), and `verify` refuses a plan of
version 1 or without the two members (exit code 3). For a task that runs no test this means the following. Gradle shows a task without a class file as `NO-SOURCE`, or as
executed if it removed the reports of an earlier build. Its actions do not run in either case.

| Task | Verdict |
|---|---|
| is disabled, or a condition of the build script skips it | `testGateVerify` fails before the engine starts, because the task did not compare its setup with the plan. There is no receipt |
| `NO-SOURCE`, without selected tests | it compared its setup, and no marker is needed |
| `NO-SOURCE`, because its patterns leave out all of its class files, and it has selected classes | no marker is needed. The other rules for a selected class stay: it is `TEST_NOT_EXECUTED`, unless it is in `mayNotRun`, or the baseline has no result of it in this task and another task with the class ran it |
| starts, but its patterns leave out all of its selected classes | it runs none and normally leaves its marker, but no marker is needed. The other rules are those of the row above |
| ended before its tests, with a class file to run | `TASK_NOT_EXECUTED` |

Known limit: if the patterns leave out a selected class but not a class nested in it, the task must finish, although the nested class may
have no test. Gradle gives the task that class file, so the task normally runs and leaves its marker.
Tested by `TasksToFinishTest` (engine) and `RealEngineUnfinishedTaskTest` (plugin, engine, and real builds).

**One plan, one project (Changed).** `selection.json` and the receipt have `project`: the directory of the project
relative to the repository root, with forward slashes, empty for the root directory. It comes from `project.projectDir`
and `project.repoRoot` of the request, so a build sends nothing new. The projects of one build share commit and working
tree, and only this member tells their plans and receipts apart. `verify` fails with `WRONG_PROJECT` if the plan is for
another project than its request, and `check-receipt` with `RECEIPT_PROJECT` if the receipt is.

**Files are read once (Changed).** `plan`, `verify`, and `check-receipt` read the head graph, the baseline files, and
the plan file once each, and parse and hash the same bytes. A file that something replaces while the command runs
therefore cannot give a receipt for a plan that was not verified: the receipt has the `planId` and the SHA-256 of the
plan that `verify` read, and `check-receipt` refuses it if another plan is in the file by then.

**What the baseline still owes.** `verify` checks the digests of both baseline files against the plan. A missing
or changed graph or coverage file after planning fails with `BASELINE_CHANGED`. The unit of comparison is the
top-level class that ran the test, the reported class, and the method or feature descriptor. A suite and a member
running on its own have separate histories. A display name is evidence for reconciliation with XML only.

- A scoped plan leaves out the results of unselected classes. A selected class owes the executions of the baseline
  over the participating tasks, including tasks that lost the class. Removing a task, changing its class directories
  or using another engine does not cancel its history. Without a base commit every recorded class owes everything.
- Each execution counts once, also when it moved to a new task. A method that ran in two tasks must still run twice.
  A shortfall without an explanation is `FEWER_TESTS`, or `TEST_NOT_EXECUTED` for a selected class with no result.
  Without an edit the class total, skips included, must also hold. A disabled container can start reporting
  its methods. **Limit.** If a disabled test disappears without an edit, more results of other methods of
  that class can hide the missing skip. They cannot replace a missing execution.
- An edit is named if the plan lists the source under `editedTests`, and with it under `TEST_WEAKENED` if that check is
  on (**Changed:** without the check any changed file counted). Compare both graphs, so moving a source and deleting a method together works. A missing class
  needs a named deletion of its source or a named edit with compiled output from that source that no longer
  includes the class. A source still on disk that produced no classes is insufficient, even if modified in Git.
  An unresolved source also leaves the class owed. An unexplained loss escalates with `TEST_DISCOVERY_CHANGED`
  in a participating task. A missing task itself causes `TEST_TASK_MISSING`. Verification still checks the loss.
- For an edited class family, the method must be gone from the graph. Spock features are identified by their
  metadata, even if a helper has the same name. A method that still exists and ran before must still run,
  including when an edit removes its last test annotation and the plan is scoped. When a method was outside
  the project graph, removing the last library supertype that could supply tests can explain its disappearance.
  If other possible library suppliers remain, the gate cannot tell which one supplied it. For deletion of a
  method the plan can also name the changed source of the declaration directly, including a test fixture.
  Both graphs must support the deletion. A fixture outside the graph may require a reviewed new recording.
- Removing a class from the explicit member list of an edited suite excuses the suite's results of that member,
  with a notice. A suite can select the reported class or any of its enclosing classes. The suite itself
  may be nested. For suites of suites, a named edit must
  break every prior path to the member and no current path may remain. A tag filter leaves the membership
  intact. With append-only checking off, the loss of a runner or its link to a surviving member that it ran
  requires a full run (`TEST_DISCOVERY_CHANGED`) so that other runners can supply the evidence.
  If only the suite ran that member in the baseline, a change of the member's shape alone need not produce
  a separate standalone result. A deleted runner, a removed explicit selection or a severed inheritance
  relationship ends that runner's obligation. A surviving
  method of a concrete test class must still execute somewhere. **Limit.** Deleting the last concrete subclass
  of an abstract test class can pass. So can severing the last inheritance link to its nested tests.
  Review the removal notices. **Limit.** Removing a package from `@SelectPackages` can fail because
  the graph has no explicit member edge to remove. List the classes explicitly before recording, or
  review the intended change and record a new baseline. **Limit.** If two suites below the same runner list a
  class, removing it from one of them is refused with `FEWER_TESTS`: a path from the runner to the member
  remains, so nothing explains that it runs once less. Review the change and record a new baseline.
- A named edit to the method's class family can explain fewer rows, with a notice. An inheriting class may also
  supply data to its nested tests. When the total drops, the method must still execute in at least as many
  distinct tasks as owed it in this plan. Two rows in one task never justify losing a second task under this
  exception. New skips are checked separately.
- The one exception to counting an execution once is a concrete parent made abstract by a named edit of its own
  source. For each surviving method one concrete subclass must meet the parent's count across tasks, subject to
  the same rule for fewer rows only if more than the abstract flag changed in the parent or the reported
  nested class changed as well. This includes nested subclasses. For a nested result that names the same
  declaring class as before, a single nested subclass of the new owner can supply the missing link. Ambiguous
  nested subclasses do not get pooled. A subclass still owes its own counts. An override counts only when it
  runs. A disabled subclass, or no subclass at all, cannot satisfy the parent. A deleted method is no longer
  owed. A concrete parent gets no credit for a subclass's results.
- A rename is a deletion and an addition. The plan runs everything and notices name removed tests and new skips.
  **Limit.** Renaming a method or class or changing a signature while disabling or filtering it can pass. Review those
  notices, also for a package move or a class split. A change of display name alone leaves history intact.
  A row replaced by another row of the same method with equal counts cannot be distinguished. An empty
  factory has one result of its own, so a change from one dynamic test to an empty factory can have the
  same count. A family edit can also mask a partial count drop caused by a filter. A missing method result
  still fails if the method exists. A reduction caused by an enum, CSV file or other external data alone fails.
  Review a deliberate reduction before recording a new baseline.

`OwedTestsModelTest` enumerates execution, skip and absence for selected small shapes with one or two owners, one
or two methods and up to three tasks. Its first model supplies a full plan. Its second model feeds equal and changed
labels through owners and XML, calls the selector for scoped runs, task removal, missing classes, unresolved sources
and two renames, and compares expected counts chosen before building the reports. It combines a source edit with
class exclusion, dropping a task, and reducing two rows per method in each task. These shapes do not form a full
Cartesian product. `ChangedTestDiscoveryTest` and `OwedTestsTest` exercise the JUnit Platform, and
`RealEngineOwedTestsTest` and `RealEngineSuitesTest` use Gradle.

**Classes without a result (Changed).** A class of the baseline that still exists was selected and had to show a
result in its task. Three everyday edits take the result away for a good reason, and a green complete run failed
with `TEST_NOT_EXECUTED`: the class is made abstract and a new subclass runs its tests, its last test is removed and
the class stays as a helper, or its tests get a tag with which another test task runs them. Now:

- *No test any more.* The plan does not select a class of the baseline in a task if the graph found a test in it
  for that task at the baseline, finds none in it in any task now, and the plan names an edit of its sources: the
  class, a nested class, a supertype, or an annotation of the project, in either graph. Named means
  that `editedTests` has that file. The graph decides with the same rules both
  times, so this is not the case of a class that another test engine runs: such a class was no test for the graph
  at the baseline either, and it stays selected. Without a base commit no edit is known, the class stays selected,
  and the message says why (section 5). It also stays selected if it **left tests behind** (**Changed**: such a run
  passed): a class of its family still has an annotation that makes a test certainly (a test annotation of JUnit,
  TestNG, jqwik, or ArchUnit, or a feature method of Spock), or it inherits from a type outside of the project that
  could declare tests, and it is in the family of no test class of the head graph. An example is a class made abstract
  without a subclass. Its tests are in the sources and run nowhere, so the run fails with `TEST_NOT_EXECUTED`, and the
  message says to add a subclass, or to delete the class or its tests. If a test class inherits its tests, that one has
  to run them (above). Known limit: if the only sign
  of a test is an annotation of a library that the engine does not know, the class counts as one without tests.
- *Tests in another task.* The graph does not evaluate tags, so a class of two tasks that share their classes stays
  a test of both. If a selected class of the baseline has no result in its task, and has results in other tasks of this
  plan, the account above decides: if the other tasks ran everything that this one ran of the class, apart from tests
  that a named edit removed, the task needs no result and a notice says so. This holds for a class that gets
  the tag of another task and for a class whose last test of this task gets it.
- *Otherwise* `TEST_NOT_EXECUTED` says what is missing: the first name that ran less often than in the
  baseline, that no other task has a result of the class, or, for a class in
  which the graph finds no test while the plan names no edit, that its tests have to come back or the class has to
  go if the graph found them before, and that it has to run if another test engine runs it. A class that loses its
  tag and then belongs to no task still fails, because no task runs it.
- These rules are about the results that the class ran itself. For a nested class that it inherits, the test owners
  say which they are (below).

Tested with real runs of the JUnit Platform for the sources: a class made abstract with a new subclass and a class
that lost its last test (both with and without the append-only check), a class made abstract without a subclass (with
tests of its own, of a base class that another class still runs, and of a base class in a library), a class that gets the tag of the other task
(also with another test name and with no result), a class that loses its tag and runs nowhere, and a class with a
test for each task whose test moves by tag.

**Test owners (Changed: new, in place of the rules for inherited nested classes).** A report names a result by the
class that declares the test. That is not always the test class that ran it: a test class that inherits a `@Nested`
class from a base class runs it, and the report says `p.Base$Cases`, whichever class ran it; a suite class runs the
tests of other classes. No rule can find that out from the reports afterwards. Gradle knows it while the tests run:
the descriptors of a result form a chain, for example `Gradle Test Run :test > Gradle Test Executor 1 > p.LowerTest >
p.Base$Cases > p.Base$Cases$Inner > deep()`. So each test task writes down **all** its results with their chains. That
file is the evidence, and the XML reports are the cross-check: `merge` and `verify` compare the two completely, and
then count every result for the test class that ran it.

*The file.* One file for each participating `Test` task, written by that task, canonical JSON (section 11):

```json
{
  "schemaVersion": 3,
  "task": ":test",
  "testJvms": 1,
  "run": "<the id in the execution marker of this task: the planId, or the recordingId>",
  "results": [
    {
      "classes": ["p.LowerTest", "p.Base$Cases"],
      "method": "check(int)",
      "executed": {"[1] x": 1, "[2] y": 1},
      "skipped": {},
      "failed": {},
      "childless": []
    }
  ]
}
```

- `testJvms` is how many test JVMs the task started: the number of descriptors `Gradle Test Executor ...`. It is 0 if a filter
  left out every class before one started.
- *Results* are the descriptors without children: every one that is not composite, which is a test, and every composite
  one that ended without a child, which is a *childless* one, for example a disabled `@ParameterizedTest`, an aborted
  or an empty `@TestFactory`, and a `@ParameterizedClass` that is disabled or has no invocation. The file has all of
  them, whatever their outcome, apart from the test run and the test JVM (the descriptors `Gradle Test Run ...` and
  `Gradle Test Executor ...`).
- `classes` is the chain: the class names of the class descriptors from the outermost one down to the result. A class
  descriptor is one whose `getName()` is its `getClassName()`. If the class name of the result itself is not null, not
  blank, and not the last one of the chain, it is added at the end. Levels without a class, as an invocation of a
  `@ParameterizedClass`, are left out. The chain is empty if nothing in it has a class.
- One entry per chain and method, sorted first by the list of class names (a prefix comes first), then by method.
  All six members of an entry are required. `method` is `getName()` of the outermost descriptor for that class below its class
  descriptor, or the result's own name if there is no such parent. Gradle 9.0.0, 9.4.1 and 9.9.4 expose Jupiter
  method signatures including injected parameters, the template of parameterized and repeated invocations, the
  factory of dynamic tests, and the Spock feature above unrolled rows. Vintage supplies the plain method name.
  During verification a bracketed row such as `legacy[x]` belongs to `legacy` when the graph has that declaration.
  To check for removal, resolve the name in the baseline and look for the same name and parameter types in
  the current class and its supertypes. A changed return type alone leaves the signature intact. A bare name prefers a method without parameters, then methods with
  parameters, then a field. A field or a different overload cannot keep a deleted method alive.
  For counting results, a bare name and a name with empty parentheses are one
  identity if both graphs show a unique no-argument void method and no field of that name. Leave overloaded or
  unknown names distinct. Spock feature names are matched only against feature metadata. A missing opaque result
  cannot be explained by a method deletion that the graph cannot confirm. **Limit.** JUnitParams names
  such as `pairs(1, a) [0]` include argument values. Removing the method can fail. Use a runner reporting
  stable method names, or review the removal and record a new baseline.
- `executed`, `skipped`, and `failed` have the tests of the chain: the display name (`getDisplayName()`) and how many
  results have it. `executed` counts the results that were not skipped, a failed one included, and `failed` those of
  them that failed. Every number is an integer of at least 1, a name without such a result is left out, and each name in
  `failed` is in `executed` with at least the same number.
- `childless` has one row for each `name` (`getDisplayName()`) and `descriptor` (`getName()`) of childless composites,
  sorted by these two, with their numbers of the three kinds; `executed + skipped` is at least 1 and `failed` at most
  `executed`. If `descriptor` is the last class of the chain, the row is a **class** that ran without any test.
- *Characters.* XML 1.0 has no way to write most control characters, a surrogate without its partner, and U+FFFE and
  U+FFFF, and Gradle writes `?` for each of them. The task writes the same into the file, in class names and names.
  Everything else is as the descriptors have it: no trimming, no Unicode normalization, no shortening. Two names that
  are equal after that are one name. The engine replaces identity hash codes in the names of file and reports in the
  same way (`p.Row@1fa3c` is `p.Row#`), so the task must not.
- The task writes the file each time it runs for a recording or for the gate, also if it found no test and also if a
  test failed, after its tests and before its execution marker, and with the id of that marker. It is deleted wherever
  the marker is deleted (section 10). A task that writes no marker need not write it.
- *A test JVM that ends in the middle of the tests* fails the task, and then there is neither the file nor the marker.
  Gradle does that for every exit code other than 0. On Linux, Gradle 9.0.0 and 9.9.4 let the task pass if the exit code
  is 0, for example after `System.exit(0)` in a test: the tests that the JVM still had to run have no result, and only
  the descriptor `Gradle Test Executor ...` ends as `SKIPPED`, which a JVM that finished never does. So the plugin
  fails the task for that result.

*Request.* `merge` and `verify` have `"testOwners": {task: file}`, with the tasks of `junitXml`. The engine knows no
default path. A request without the member is a usage error (exit code 3), as for any member.

*Rules of the engine*, the same code for `merge` and `verify` (`TestOwners`):

1. **Marker, file, and reports belong together.** A task with an execution marker needs the file, and its `run` is the id
   in the marker. Whether that is the id of this run is the question of the marker, as before (`STALE_EXECUTION`). A task
   without a marker did not finish: if it has a `TEST-*.xml` file, nothing says who ran it, and it is refused.
2. **The form is exact.** Check the members and numbers above, no repeated chain and method pair, no childless
   row twice, `schemaVersion` 3 and the requested `task`, and no result if `testJvms` is 0. Sums that an `int` cannot hold are
   refused as well.
3. **File and reports agree**, in both directions: for every reported class and name the numbers of results that were
   executed, skipped, and failed are equal, with the identity hash codes replaced. A test is in the reports under the
   last class of its chain and its display name. What Gradle does with a childless composite depends on its version,
   and the reports must agree with one of the two forms as a whole:
   - Gradle 9.4.1 and 9.9.4 write a test case for each one with its display name. The class is the last one of the
     chain. For a class without any test, it is the class before it in the chain, or `Gradle Test Run <task>` if there
     is none.
   - Gradle 9.0.0 writes one only for a skipped one that is not a class, and names it by its `descriptor`.
4. **A result counts for the outermost class of its chain**, more exactly for the top-level class of it, which is the
   part of the name before the first `$`. A childless composite counts under its method descriptor and the last
   class of the chain whether the reports have it or not. A **class** without any test counts as one skipped
   test of itself under its binary name each time. Gradle reports it as a success also if it was
   disabled or its `@BeforeAll` gave up. A failure that a report has for a suite and not for a test case counts for every
   test class with a result under that name, or for the top-level class of the name if there is none.
5. **Anything else fails closed.** `merge` refuses the recording. `verify` ends with exit code 2, one line
   `TEST_OWNERS: <sentence>` for each problem, and no receipt. The sentence names the task and the file, for rule 3
   the reported class, the name, and both numbers, and the remedy: run the build again, so that the task writes
   reports and file together. If that does not help, another task writes `TEST-*.xml` files into the directory of the
   JUnit XML reports of the test task, or this version of Gradle reports something in a form that the engine does not
   know (**Changed**: it named the directory in which the gate keeps its copies). If the
   reports have a merged retry (`flakyFailure`, `rerunFailure`, and the same with `Error`), the sentence says to turn
   `reports.junitXml.mergeReruns` off, which writes several results as one test case. A result with an empty chain is
   refused with a sentence of its own: a gate that selects test classes can neither select nor miss it. So is one with
   the class `UnknownClass`, which is what Gradle writes for a descriptor without a class. One such case has a sentence
   that says what to do (**Changed**: it was told to run the build again): a suite of JUnit 4 that lists nothing that
   JUnit 4 can run, for example only specifications of Spock 2, is a test of `UnknownClass` with the name of the suite
   in the file, and one of `Gradle Test Run <task>` in the reports.

*Retries.* A plugin that repeats failed tests, such as `org.gradle.test-retry`, makes each attempt a result of its own.

- In a **recording** a marker says that no test failed for good, because the task does not ignore failures there. So a
  failed result with a success of the same row is an attempt, and it does not count: the baseline has what a clean run
  has. A retry can also repeat tests that passed: a method with all its invocations, or a nested class for each class
  that inherits it. So if a row has an attempt, every row of the same test class or of the same reported class needs
  exactly one result that did not fail. Else nothing says whether two results are two tests with one name or one test
  that was repeated, and `merge` refuses the recording: record again. A row without any success has failed, also
  if the retry reported its success under another name or chain.
- In a **gate run** every failed result is `TEST_FAILED`, also with a success of the same row. The gate itself sets
  `ignoreFailures`, so that `verify` can report all failures, and the task goes on after a test that failed for good.
  Two invocations of the same method can have the same display name, so the gate cannot distinguish a retry
  from a broken second invocation by this name alone.
  With a retry plugin a flaky test therefore still fails the gate, and the run has to be repeated.

*The recorder names the same class.* A shard names the test class that ran: the outermost class of the chain. `merge`
compares the two: a class that ran a test and is in no shard of its task, and a class that a shard names and that has
no result, refuse the recording. The message for the first one names the other classes whose tests it
ran, if there are any. For a JUnit 4 suite (`@RunWith(Suite.class)`, `Enclosed`) the recorder names the suite. For a
suite of the JUnit Platform (`@Suite`) it names the suite as well (**Changed**: it named the listed classes, "a suite
class only lists test classes"). The reasons: a member class of a suite normally runs on its own too. If the results
of both runs count for the member, every run that selects only the member has half of the results that the baseline
has, and fails with `FEWER_TESTS`; a suite that is selected because its source changed never has a result, and fails
with `TEST_NOT_EXECUTED`; and a suite that runs its members with other options of the platform is credited to a class
that ran without them. With the suite as the test class, nothing about it is special: it is selected for everything
that it ran in the recording, the classes of its members included, and it has its own results to show.

After rule 4 every test class has the results that it ran. In the version 2 inventory the entry of `p.LowerTest`
has the method counts of `p.Base$Cases` that `p.LowerTest` ran, and that of `p.OldSuite` those of `p.OldTest`
that the suite ran. All rules of this section then hold for an inherited nested class
and for a member of a suite as for a test that the class declares itself, without an exception:

- A class is executed if it has a result, and that can be a result of an inherited nested class alone.
- A new class, a deleted class, a renamed class, a class that moves to another task by its source set or by a tag,
  and a class that no task runs after a typing error in its tag are found by the rules above (`TEST_NOT_EXECUTED`,
  `FEWER_TESTS`, `NEW_SKIP`, the account, classes without a result), each for the class that it happened to. The
  message adds the class that ran if the reported class does not say it: `p.Base$Cases (run by p.LowerTest)`.
- The plan selects a test class for the reasons that every class has. It does not select the other classes that inherit
  the same nested class with it any more (`SHARED_RESULTS` is gone, **Changed**).
- An edit of the base class that can take tests away (its source is in `editedTests`) excuses a test that it removed for every class that inherits from it, as it does for a test that the base
  class declares for its subclasses. It does not excuse a class without any result, and no additional skip.
- A base class in a library needs nothing special: the chain names the test class of the project that ran its nested
  class.
- A disabled `@ParameterizedClass` can be recorded. If it previously ran methods, their missing executions fail
  verification. A class-level result cannot stand in for them.

*Seen*, not promised by Gradle: the chains and both forms of the reports, in probe builds with Gradle 9.0.0, 9.4.1, and
9.9.4 and JUnit 6.0.3 (two levels of inherited nested classes, both kinds of suites, a suite in a suite, `Enclosed`,
disabled, aborted, empty, and failing factories, templates, and parameterized classes, failing and aborting
`@BeforeAll` and `@AfterAll`). A version that writes something else is refused by rule 3 where it matters. Known limits,
all of them refused and not passed: with Gradle 9.0.0, a factory that aborts after its first tests, because this
version writes a test case for it although it has children; tests of an engine without classes in a `@Suite`, with
Gradle 9.4.1, which reports them under the suite and not under the name that their descriptor has; and with Gradle 9.4
and later, descriptors with the same names on the whole path, which are one node there.

The engine tests construct the file from JUnit Platform events. `InheritedResultsModelTest` compares declared
and inherited results under supplied full plans. Its separate oracle checks required failures and clean cases.
For some additional skips it checks only equivalence. Plugin tests exercise actual Gradle descriptors and reports.

**Skipped tests (Changed).** `verify` fails with `NEW_SKIP`, in every mode, if a skip can stand in the place of an execution
of the baseline. For each unit of the account above that a task skips more often than in the baseline:

- *An execution of it is missing* in all tasks together: `NEW_SKIP`, wherever the skip turns up, also in a task that the
  baseline does not know (**Changed**: a test that moved to a new task and was disabled there passed). No edit excuses it.
- *All its executions are still there.* A skip that came along from another task is not new. A test that never ran takes
  nothing away if another task runs it too now, and neither does a skip in a task that the baseline does not know, for
  example one that runs the same tests with another Java. Every other additional skip is `NEW_SKIP`.
- *The baseline does not know the unit.* Print a notice naming the skipped method. The check of each missing
  execution still applies independently. A new name does not inherit a skip or an execution from another name.
  Once the baseline records the new unit its results are compared as usual.

**`check-receipt` (Changed: new).** For a job that must know that the tests of a commit passed, for example a release. It
reads the receipt of a run and the plan, nothing else: not the working tree, not the reports, not the baseline. Members:
`receipt` (the file that `verify` wrote), `selection` (the plan file of that run), `requireSealed`, `head` (the expected
commit as the full id; `null` or absent means the commit that is checked out in `project.repoRoot`), `allowDirty` (`null`
or absent means `false`), and `modes` (the accepted modes, at least one of `preflight`, `shadow`, `authoritative`; anything
else is the configuration error `modes`). Exit code 0 prints `Receipt accepted: <outcome>, mode <mode>, commit <id>,
decision <decision>, seal <algorithm>` and `Note:` lines: one for a plain seal, and one if the run had files in the
source directories that the commit does not contain (`localFiles`, section 5), which names up to ten of them. Exit code 2 prints one line
`<CODE>: <sentence>` per problem on stderr and nothing on stdout:

| Code | When |
|---|---|
| `RECEIPT_MISSING` | there is no file; nothing else is checked |
| `RECEIPT_UNREADABLE` | it is not a JSON object, or `outcome`, `commitSha`, `mode`, `project`, `selectionSha256`, or `dirty` is absent or has the wrong JSON type |
| `RECEIPT_TYPE` | `type` is not `RUN`, for example the receipt of a baseline; nothing else is checked |
| `RECEIPT_NOT_KEYED` | `requireSealed` is true and the receipt does not name the seal `hmac-sha256` |
| `RECEIPT_SEAL` | the rule of section 5 for seals: no seal, the content does not match it, sealed with a key but `TEST_GATE_SEAL_KEY` is not set, or sealed without a key although it is set |
| `PLAN_MISMATCH` | the plan file is absent, cannot be read, or its SHA-256 is not `selectionSha256` of the receipt; or (**Changed**) the plan with that digest is no valid plan, or says something else than the receipt in `planId`, `decision`, `mode`, `commitSha` (`headCommit` of the plan), `dirty`, `project`, or `sourceFilesSha256`. The message names each such member with both values |
| `RECEIPT_NOT_PASSED` | `outcome` is not `PASSED` |
| `RECEIPT_PROJECT` | (**Changed**: new) `project` of the receipt is not the project of the request |
| `RECEIPT_COMMIT` | `commitSha` is not the expected commit |
| `RECEIPT_DIRTY` | the run had uncommitted changes and `allowDirty` is not true |
| `RECEIPT_MODE` | `mode` is not among `modes` |

The key comes only from the environment variable `TEST_GATE_SEAL_KEY`, never from the request. With `requireSealed`
false, a plain `sha256` seal is accepted if no key is set. **A plain seal is a digest and not a signature:** it shows
that the file is intact, and whoever can write the receipt can also write the seal. Only a seal with a key that the
writer of the receipt had and others do not have says more, and the command claims nothing beyond that. The receipt
says what `verify` found for the working tree of that run; `check-receipt` does not repeat any of it.

`failClosed` from the README DSL does not exist (**Changed**): there is no way to turn it off.

**Configuration errors (Changed).** Exit code 4 means that the build or the repository is set up in a way that the gate
cannot work with, and that the user can correct it. Stderr then has exactly one line:
`Configuration error (<option>): <message>`. `<option>` is the setting as the build script names it: `policy.canaries`
and `policy.sourceReadingTests` (a class that is not a test of the project), `policy.ignored`, `policy.alwaysFullRun`, and
`policy.sourceReadingTests` (a glob with unsupported syntax), `policy.disabledRules` (an unknown rule id),
`policy.perCallCallbacks` (a malformed callback), `adapters` (an
adapter that is not on the class path), or `repository` (no Git working tree, which includes a bare repository and a
`.git` directory, no checked-out commit, or no `git` executable).

**One line per message (Changed).** Every message on stderr and every line that a command writes to stdout (summary,
notes, explanation) is one line, for all exit codes. A line break, a tab, or another control character in it, which
can come from a glob, a file name, or a setting of a test task, is written as in a Java string (`\n`, `\t`,
`\u001b`).

**No result of an earlier run (Changed).** `graph`, `plan`, `verify`, `list-tests`, `start-part`, and `verify-parts` delete the file named by `output` as the
first thing after the request was read as JSON, before the schema version or any other member is looked at. So a
request with a wrong or missing member, and every later failure, leaves no graph, selection, or receipt of an earlier
run behind. Only what can be such a result is deleted: a regular file at an absolute path (a relative path, a
directory, and a link are left alone; the command then fails where it checks or writes the member). If any other
string of the request, at any depth, is the same path, the command deletes nothing and fails with exit code 3: it
would read what it has just deleted, or overwrite one of its inputs. If the old file cannot be deleted (on Windows a
file that another program holds open), the command fails with exit code 3 and names it. A request that is no JSON
object, or has no usable `output`, names no file to delete. `merge` and `merge-parts` are the exception on purpose: they
keep the old baseline until the new one is complete. For the receipt of a part, `merge` with `part` does what the others do
for `output`: it deletes the file named by `part.output` first, by the same rules. A `part` that is no object, `null`
included, is refused and never taken for a complete recording.

**Modes.** `preflight` and `authoritative` are the same to the engine: both select, escalate, and verify in the same way.
The mode is only written to `selection.json` and to the receipt, so that whoever accepts a receipt as evidence can
require `authoritative`. The engine itself rejects nothing because of `preflight`. Only `shadow` changes the plan: it adds
`SHADOW_MODE`, which runs everything, and `verify` then compares the failures with `wouldSelect`.

**Summary of `plan`.** One line `SCOPED: <n> of <m> test classes (<p>%)`, or `FULL: <CODE>: <sentence>` for the first
escalation, `  also: <CODE>: <sentence>` for up to four more, the number of the others, and what the selector alone would have
chosen if only `FORCED`, `SHADOW_MODE`, or `KILLSWITCH_ACTIVE` made the run full. After that, in both cases, one line
`  policy.ignored leaves out <n> changed files: <path>, ...` with up to five of `ignoredChanges` and the number of the
others, if there are any (**Changed**: new). Source files of unrelated projects have a line of their own (section 14). The classes in `mayNotRun` are in no number, also not in the line of the
shadow check: a line `  Not counted: <n> chosen classes ...` says how many of them were chosen (**Changed**: new,
`classesThatMayHaveNoTestAreNamedButNotCounted`). The codes are those of section 8. The
share is rounded to the nearest tenth of a percent, but is never `0.0%` for a selection and never `100.0%` for less than
everything.

## 10. Gradle behavior

**What the gate protects against (Changed).** Mistakes, stale state, and ordinary build logic: whatever a plugin or a
careless build script does, such as a disabled or skipped task, a filter that an action sets, a file that an earlier build
left, an output that was moved. It does not defend against a build script that deliberately deceives it; such a script
can always write the files that the gate reads. A contrived case that a few lines close is closed, and the others are
named as limits in this section.

- Activation: `testGateVerify` in the task graph turns the gate on for all participating `Test` tasks; a plain `test` run is
  unaffected. `-PtestGateCollect=true` turns recording on. Both decisions happen at configuration time.
- Two participating tasks of one project whose names differ only in upper and lower case (`test` and `Test`) fail the
  build, on every system (**Changed**): the marker and the copies of the reports of a task are kept under its name,
  and on Windows and macOS the two names are one file. One of the two can take part.
- While active, `Test` tasks run after `testGatePlan` (`testGateVerify` depends on both), are skipped if nothing is selected
  for them, do not fail the build on their own (`testGateVerify` does), and are never up to date or from the cache. They read
  `selection.json` in an action directly before the action of Gradle that runs the tests, and check themselves and write
  their test owners and then their execution marker in an action directly after it (**Changed**: not `doFirst` and `doLast`). The same holds for the two
  actions of a recording. Gradle's own action is found by its class; a task that does not have exactly one fails.
  Not prevented, because only a script that means it does this: an action that is put into the list by index, between
  ours and Gradle's.
- Every step of a run needs the step before it from the same build (**Changed**). One build service per project knows
  what this build has done: `testGateGraph` asks it for the tasks that write classes, `testGatePlan` and the start of a
  recording for the graph, `testGateVerify` for the plan, and `testGateMergeCoverage` for the start of the recording. A
  step that is disabled or that a condition skips fails the next one, so a plan, markers, reports, or shards that an
  earlier build left cannot stand in for it. The plan and the start of a recording also fail if the class files of a
  test task are not the ones that `testGateGraph` found; the start of a recording runs after `testGateGraph` for that.
  `build/test-gate/run.json` has what the run goes by: the setups, the class files, and what a part of a recording has. In
  a gate run, `selection.json` has the selected tests. The service keeps the text of both, and each step and each test task
  that reads such a file fails if it has another text (`... changed while the build ran, or it is not the file that the test
  gate wrote for this run`). The id in it would not show that. The text is kept by what it is for, not by the path: a script
  that gives a task a file of its own cannot give it other content.
  In a gate run the last reader of `run.json` is a test task: `testGateVerify` does not need that file.
- The gate accepts that a participating task had nothing to run only if the task compared its complete setup with
  the plan in this build, after everything that it depends on (**Changed**). A plan is made before the task has its
  turn and can be wrong about it. When Gradle asks the conditions of a participating task, which it also does for a
  task without selected tests, the condition of the gate compares the filters, the options, the candidate classes,
  the class path with its digests, and the class files of the project with what the engine was told, and the
  build service notes that. `testGateVerify` fails if one participating task has no such note, selected or not
  (`testGateVerify cannot accept this run: :test did not compare itself with the plan in this build`): the task is
  disabled, or a condition of the build script, which Gradle asks before ours, skipped it. So a resource that a
  dependency of the task writes after the plan fails the task although the plan selects nothing for it, and
  `enabled = false` or `onlyIf { false }` on a participating task fails the gate with and without selected tests. A
  task that should not take part must be left out of `testGate.testTasks`.
  A failure in that condition is the failure of the task. Gradle says of a condition that throws only
  `Could not evaluate onlyIf predicate`, and shows the reason only with `--stacktrace`. So the condition keeps the
  reason and lets the task start, and the first action of the gate, before any test, fails with it:
  `Execution failed for task ':test'` and the reason below it. The tests of the plugin run their builds without
  `--stacktrace` (**Changed**), so every message that a test looks for is in the output of a plain build.
  If Gradle skips all actions for lack of sources (`NO-SOURCE`), `testGateVerify` reports the saved reason
  before checking for a disabled task. An empty suite that compared its setup passes.
  Named limit: a build in which the tasks of the gate and the test tasks are all disabled or skipped together is
  green and has no receipt. Neither a plan nor a test nor `testGateVerify` ran, so no code of the gate had a say; a
  test shows it. A release must therefore ask for the receipt (`testGateCheckReceipt`) and not only for the exit
  code of the build.
- The class files of the project must stay as the graph found them (**Changed**). A class path names the class
  directories of the project without a digest, because their content is the business of the graph. So nothing else
  would notice a class file that is replaced under its name after `testGateGraph`: the plan would find nothing
  changed, and the tests would run code that it knows nothing about. `testGateGraph` takes the SHA-256 of every
  class file below the class directories that it gives the engine (those of the production code and of every
  participating test task), directly before the engine reads them. `testGatePlan` and the start of a recording
  fail if a class file there has other content, is gone, or is new. Each participating task fails if one has other
  content or is gone, when Gradle asks its conditions and directly before and after its tests, with up to five
  names
  (`The compiled classes of the project changed after testGateGraph had read them: demo/Calculator.class has other content`).
  A class file that appears after the plan does not count: tests may add class files, and may write one again with
  the same bytes, but must not change or delete one that the graph read.
  Cost: each class file is read once for the graph. A later comparison reads the attributes of each file, and the
  file itself only if the cache of digests cannot vouch for it (below). The `--info` output of `testGateGraph`,
  `testGatePlan`, and each test task has the times.
  Not covered: a file in a class directory that is no class file, such as the list of compiled Grails views
  (`gsp/views.properties`), because a test may write such a file again in every build; the resource directories of
  the project, whose files the graph knows by their sources and into which tests may write; a class file that
  appears after the plan; and what the cache of digests does not notice.
- In a gate run, `testGatePlan` deletes the run receipt, `summary.md`, shards, markers, test owners, and `TEST-*.xml` of all participating tasks, also of
  tasks that a condition then skips, and no other file: the report directory can belong to something else, too. It also
  empties the directories with the copies of the reports. The start
  of a recording deletes the same, apart from the receipt and `summary.md`. For a part it deletes the files of an earlier part, before
  anything else. The run receipt, `summary.md`, and the files of an earlier part go sooner if they can: when the task graph is ready, and in a
  build from the configuration cache when the first task ends. So a build that fails early leaves none. `testGatePlan` without `testGateVerify` in the task graph is a
  preview: it replaces `selection.json` and `summary.md` and deletes nothing else. With `testGateStartParts` or `testGateVerifyParts` it is none (**New**, section 13):
  it writes the state of the run and deletes the receipt and `summary.md`, and it leaves the markers and the reports, because no test runs in that build.
  `testGateRunPart` deletes what a gate run deletes, the receipt and `summary.md` too.
- The engine reads copies of the reports, one directory of the gate for each task
  (`build/test-gate/reports/<task name>`) (**Changed**). Gradle lets several `Test` tasks write their JUnit XML into one
  directory, and when it writes the reports of a task it removes the `TEST-*.xml` that it finds there. So a task
  outside of the gate that runs later replaced the report of a failed test with its own green one. Directly before
  Gradle's action, a participating task notes the reports in its directory (size, time, SHA-256); directly after it,
  before the checks and the marker, it copies those that are new or different. A report that is wrongly taken for an
  old one is missing in the copy, which fails the gate. Two participating tasks may share a directory. This relies on
  Gradle not running two tasks at the same time that declare one output directory; a test shows that for three test
  tasks with `--parallel` and the configuration cache, and that they do run at the same time with separate
  directories. Not covered: something that writes reports into that directory without declaring it as an output while
  the tests of the task run.
- The build fails if the plan of a gate run selected something, or tests of a participating task ran, and
  `testGateVerify` did not start (**Changed**): it is disabled, or a condition skips it. That holds also if the test
  tasks were skipped in the same way, so that nothing ran at all. The tests cannot fail the build themselves, so the
  build would be green whatever they did, and without a receipt. The build service of the project fails when Gradle
  closes it at the end of the build, with and
  without the configuration cache and with `--continue`; tested on Gradle 9.0.0, 9.4.1, and the version of the
  wrapper. It stays quiet if a task failed, because the build is red then, in a dry run, in a preview, and if the plan
  gave the tasks nothing to do. In the same way, the build fails without `testGateRunPart` after the start of a part, and without
  `testGateVerifyParts` after its plan (section 13). Not covered: `-x testGateVerify` is no gate run at all, and the tests then fail the
  build themselves.
- The receipt of the last run must not survive a run that fails before the gate has a say. A gate run deletes it
  (`receiptFile` of `testGateVerify`, by default `build/test-gate/receipt.json`) when the task graph is ready, before any check of the plugin can fail the build, and
  again when the first task of the build ends, whatever the task and its outcome: a build from the configuration cache
  does not run the first step. Tests cover a rejected `-x`, a compiler error and a failing resource task in builds from
  the configuration cache with `--continue` and `--parallel`, a dependency that cannot be resolved, and a receipt and
  a plan that a build script moved. `--dry-run` ends no task and deletes nothing, with and without the configuration
  cache.
  Not covered, because no code of the plugin runs: a build that fails before its task graph is ready (a build script or
  settings file that does not compile, a plugin that fails, an unknown task), and a Gradle process that is killed
  before the first task of a build from the configuration cache has ended. A receipt and a plan of an earlier run of
  the same commit survive such a call, and nothing in them tells them from new ones: `testGateCheckReceipt` accepts
  them. So a release needs both, the success of the gate step in the same job and a fresh checkout without the build
  directory of an earlier run. It also compares `commitSha`, `dirty`, and the seal of the receipt, which
  `testGateCheckReceipt` does.
- Every task that writes into a class or resource directory of the project must do its work. `testGateGraph` fails if a
  condition (`onlyIf`, `enabled = false`) skipped one, because old class files hide every change. Executed, up to date, from the
  build cache, and without source are fine. A condition that we add last tells the difference, also with the configuration
  cache. A compiler with `failOnError = false` and a local writer that is not a dependency of `testGateGraph`
  fail the build. For a shared suite compiled in another project, the graph depends on the build dependencies
  of the class directories, and what these depend on. Use its `classesDirs`
  or declare the producer with `builtBy` (**Changed**).
- Class directories of a test task that are plain files do not say who writes them (**Changed**). `testGateGraph` then
  depends on every task of the same build that the test task depends on, directly or not, and that writes there by its
  declared outputs, also in a preview without the test task. Before, a preview on a clean checkout had no
  tests for such a task and said nothing, and a run failed only by Gradle's check for implicit dependencies.
  A writer of another build must be declared with `builtBy`; otherwise the run fails
  (`... writes to the classes of :it, but testGateGraph does not wait for it.`). If no task is known to write to a
  class directory, `testGateGraph` fails if the task has no class file at all, and prints a note if it has some; and
  the test task fails if a class file is there that was not there when the run started, because it can be a test that
  the plan does not know. Each directory counts on its own, and a task without outputs, such as `testClasses`, stands
  for the tasks that it depends on. A task without class files whose writers are all known works, with a note, and so
  does a task whose include and exclude patterns leave out every class file that it has. With isolated
  projects the gate cannot ask for the writers of other projects, so a task without class files gets only the note.
  Known limits: a task that writes there without declaring it as an output, an action that ends its task with
  `StopExecutionException`, and a condition that another `whenReady` hook adds after ours are not detected.
  Only tasks of the task graph are inspected, by name, so the gate configures no task that would not run anyway.
  The compilers of precompiled Grails views are looked for only with the Grails adapter, and by their names
  (`compile...GroovyPages`, `compile...Views`), so that the plugin creates no compile task of another plugin to ask
  what it is (**Changed**). A test registers a compile task that fails when it is created.
- For every other task that builds something for the class path of a participating test task, the rule is about what
  the task left from an earlier build (**Changed**). These tasks are the task dependencies of the class paths,
  followed through all projects, that declare an output: the archive, compiler, resource, and generator tasks of the
  projects that this one depends on, in the same build and in included builds, the jar of the project itself, and
  what those need. A condition may skip one of them as long as nothing uses a file below its declared outputs.
  `testGatePlan` and the start of a recording fail if such a file is on the class path of a participating test task,
  which includes the files that the manifests of the jars there name (**Changed**),
  or among the declared inputs of another of these tasks that did run
  (`A condition skipped :lib:compileJava, and :lib:jar reads what it left from an earlier build: <file>`, with
  `(of another build)` for an included build): the old file would be compared with the baseline, found unchanged, and
  tested in the place of the code. So a generator with `onlyIf` that left no sources, an optional report that no task
  reads, and a task whose output was deleted do not stop the run; old generated sources that the compiler reads, and
  an old jar on the class path, do. If the outputs of the skipped task or the inputs of its reader cannot be
  determined, the run stops, and the message says how to keep such a task away from the class path (let `check`
  depend on it). A file is looked for when the reader starts and when the run is planned, so the outputs of a task are
  never resolved before the tasks that it depends on have ended. `-x` on such a task and a compiler there with
  `failOnError = false` fail the build.
  An included build that has plugins of this build runs their tasks before the task graph is ready, and the same tasks
  can build a library of the test class path (**Changed**: this failed with `Cannot call Task.usesService`). Their
  outcome is known then, and one that a condition skipped fails the run, whether or not something uses what it left.
  Use `files(data).builtBy(stage)` to declare a class path producer. With plain `dependsOn`, the gate also
  checks scheduled dependencies of the plan, recording preparation and participating tests for outputs on
  the resolved class path (**Changed**). It checks each after its dependencies have had their turn. A task
  needed by the test alone may run after the plan. A skipped report outside the class path is harmless.
  The check for a skipped input of an intermediate producer applies along declared class path dependencies.
  Known limit: a file that a task reads without declaring it as an input.
  Not supported: with isolated projects Gradle does not let a project ask for task dependencies, so nothing of this is
  checked for other projects, and `testGatePlan` and the start of a recording say so in one line of their output. A
  test shows the line and the skipped compiler that is not noticed. A listener for the end of tasks would name the
  skipped tasks of other projects, but not what they write or who reads it, so it could only refuse every condition
  in every project.
- A test task fails if its filters, options, candidate classes, or its class path differ from what the engine was
  told: when Gradle asks its conditions (**Changed**), directly before its tests (**Changed**), and directly after
  them, for example because of a `doFirst` or of a task that ran in between. It then writes no marker, so there is
  no receipt and no baseline. No other action runs between the last two checks and the tests, so an action that
  narrows the task and a later one that puts it back are seen. An action of a task that the plan gives nothing to do
  does not run, so it is not seen; everything that is there when Gradle asks the conditions of the task is compared,
  as the rule above says. The setup of every task is also described and compared with the baseline when the run is
  planned, so a changed or missing jar of the project is noticed although the plan selects nothing for the task.
  A class file that was not there when the run started does not count: tests may add files to the class and
  resource directories of the project, and no pattern can have hidden a file that did not exist. A directory on the
  class path that the project does not build must stay as it is. A task that writes a file of the class path must
  run before the plan: the collection says that the task builds the file (`builtBy`), or every task that
  describes the tests depends on the task: `testGatePlan`, `testGatePrepareRecording`, `testGatePreparePart`,
  `testGateListTests`, and `testGateMergeParts`. The failure says so.
- The class path of a task, as the engine gets it and as the two checks compare it, is one ordered list of entries
  (**Changed**). One model in the plugin (`TestClassPaths`) makes it for the plan, for the recording, and for the
  checks. The engine shows an entry without its last word and compares the whole list, so another order alone is
  `TEST_CLASSPATH_CHANGED` ("the order").
  - A class or resource directory of the project that the graph knows: `<name> (project)`. Its content is the business
    of the graph. The name does not depend on the machine: `build:<path below the build directory>`,
    `project:<path below the project directory>`, and for a directory outside of the project
    `outside:<source set>:classes:<directory name>`, `outside:<source set>:resources:<directory name>`, or
    `outside:<directory name>` if it belongs to no source set (**Changed**). Two different directories that would get
    one name fail the build: the engine could not tell them apart, and a swap of the two would be no change. The entry
    keeps its place, also if
    the directory does not exist yet, because the first of two files with one name wins: main resources before test
    resources is another class path.
  - The jar of a source set of the project: `<jar name> (project)`, followed by one entry for each thing in the jar
    that the directories of its source set do not explain: `<jar>!<entry> <SHA-256>` for an entry that is not in the
    directories or has other content there (manifest, license, notice, index, filtered resource),
    `<jar>!<entry> duplicate` for a second entry with one name, and `<jar>!<entry> absent` for a file of the directories
    that the jar leaves out. An entry that equals the file of that name in the directories gives nothing, so an edit of
    a plain resource does not change the class path and stays with the rules for resources.
  - Any other file or directory: `<file name> <SHA-256>`, for a directory of the names and digests of its files.
  - A file that the manifest of a jar names (`Class-Path`), directly after that jar (**Changed**):
    `<jar name> -> <file name> <SHA-256>`, or `<jar name> -> <name> (project)` and what follows it for a directory
    or jar of the project. The JVM loads these files although Gradle does not list them. A file that such a file
    names follows in the same way, each jar once. A reference that leads to no file gives no entry, which is the
    case for the manifests of most libraries in a Gradle cache; the file is an entry, and so a changed class path,
    as soon as it exists. The references of a manifest are kept with the digest of the jar, so a jar is opened for
    them once in a build.
    A reference is resolved as the class loader of the JVM resolves it (**Changed**): as a URL against the URL of
    the jar, which starts from the real place of the file, by the URL handler of the platform. So on Windows a
    backslash is a slash (`lib\support.jar`), and nowhere else. A reference that ends with a slash names a
    directory, any other one an archive; a directory without the slash and an archive with it are nothing to the
    JVM and give no entry. Escapes are bytes of UTF-8. A URL that is no file URL, and a file URL with a host other
    than `localhost` outside of Windows, give no entry. A reference that is no URL at all (a drive letter as in
    `c:x.jar`, an unknown scheme) makes the JVM give up the whole manifest, so none of its references gives an
    entry. A percent sign that starts no escape fails the step with the name of the jar: Java 21 fails on such a
    reference when a class is looked up and Java 25 ignores it (seen with Corretto 21.0.11 and Corretto 25), so its
    meaning cannot be established. A test compares 23 references with a class loader of the JVM that runs it; it
    has run on Windows with Java 21 and 25, and on no other system yet.
    Named cost: a reference that ends with a slash and names a large directory is read whole.
  - One list of files stands behind these entries (**Changed**): the class path of the task without the recorder,
    and after each jar the existing files that its manifest names. The entries are made of this list, the check for
    what a skipped task left searches it, and the engine gets it as `testClasspath`.
  - The jars of the recorder are left out.
  A baseline of an earlier version of the plugin has other entries, which gives one full run and then needs a new
  baseline.
- One cache of digests lives as long as the build, in the build service of the project: the tasks of a project share
  most libraries, and each class path is read when the run is planned and before and after the tests of its task. A
  file is read again unless its size, modification time, and file key are the same, and it was more than three
  seconds old when it was read (the rule of Git for its index, with the coarsest clock of a file system). Not
  noticed: a file that is changed in place to the same size and gets its old modification time back.
- Test owners (section 9, **Changed**): while the gate or a recording is active, a `TestListener` on every participating
  `Test` task notes every result with its chain of classes. The listener is made and added in the action directly before
  the tests and taken away in the action directly after them, so it is no part of the configuration cache, and each
  execution starts with an empty one. It follows `beforeSuite` and `beforeTest` as well: a composite that ends and had
  no child is a childless one. The file is `build/test-gate/executions/<task name>.owners.json`, next to the marker
  `<task name>.txt`, and an output of the task as its reports are. A participating task is never up to date or from the
  cache (above), so nothing restores an old file; if something did, its `run` is not the id in the marker and the engine
  refuses it. A plain `test` run has no listener, writes nothing, and uses the build cache as before.
  - Marker and file. The action that ends the task compares its setup, writes the file, and then the marker with the
    same id, each through a file next to it that it renames. If one of the two cannot be written, it deletes both and
    fails. The action before the tests deletes both, the marker first. So a marker says that the file is complete. A
    task without a marker has no file either: one whose setup differed, one whose test JVM ended before its tests did,
    a recording with a red test, and one for which the plan has nothing. The one exception is a build that is killed
    between the two writes, which leaves a file without a marker.
  - Characters. For each one that XML 1.0 cannot have the listener writes the question mark that Gradle writes into the
    report. That is what the writer of Gradle does (`SimpleMarkupWriter`, read in 9.9.4) and no documented rule: with a
    version that writes something else, rule 3 of the engine refuses a run with such a name. The tests have a surrogate
    without its partner, U+FFFE, and U+FFFF in a name, and no control character that reaches Gradle: JUnit 6.0.3
    replaces those in a display name itself.
  - Size. The listener has one entry for each chain and name until the task ends, and writes the file entry by entry. A
    unit test has a hundred thousand results with a name each.
  - Tested with builds of Gradle 9.0.0, 9.4.1, and 9.9.4 (`TestResultShapesTest`, `TestOwnersTest`, with the stub
    engine: it requires the file of each task that ran, for that task and that run, in the canonical form of the
    engine). The tests write down every row of the task and compare the file with all test cases of the copied reports
    as rule 3 does, for every class and in both directions: inherited nested classes on two levels, in a recording and
    in gate runs that use one entry of the configuration cache for different plans; a skipped factory that moves from
    one class to another while the reports stay equal; parameterized, repeated, dynamic, disabled, aborted, and failing
    tests; childless templates, factories, containers, and classes; failing and aborting `@BeforeAll` and `@AfterAll`;
    a disabled class and a class without a test left by a tag (it has no result); a nested class of an interface; a
    suite of the JUnit Platform and of JUnit 4 whose members run on their own as well, a suite in a suite, `Enclosed`
    and `Parameterized`; Spock; and a listener and a closure of the build script that hear every result.
  - Tested with Gradle 9.9.4 only: a base class in another project; three test JVMs at once with a new one for every two
    classes, and JUnit Jupiter with several threads in a gate run; `--build-cache`, where the task runs each time;
    no marker and no file after a test JVM that ended, after a red recording, for a task changed in a `doFirst`, and if
    one of the two cannot be written; and two tasks that split their classes by tag, where a class with a typing error
    in its tag has no row in any task.
- `reports.junitXml.mergeReruns` is off for a participating task while the gate or a recording is active
  (**Changed**): it writes all attempts of a retried test as one test case, which does not agree with the results
  (section 9). The plugin sets it when the task graph is ready, and the comparisons directly before and after the tests
  refuse a task in which a later hook turned it on again. An action of the task cannot: Gradle has fixed the value by
  then. A plain build keeps what the user configured. Tested with the test retry plugin 1.6.6 on Gradle 9.0.0 and
  9.9.4, in a gate run, a recording, and plain builds before and after them.
- A `--tests` option on a participating task fails the build while the gate or the recording is active, also for a task
  of an included build, and so do the same patterns from a build script (`testNameIncludePatterns`), also in an action.
  The plugin reads them from the task and does not search the command line (**Changed**), so `--tests` and
  `--test-dry-run` on a `Test` task that does not participate are left alone.
- The lists among the discovery settings of a task (`includes`, `excludes`, the filter patterns, tags, and engines) are
  sorted JSON arrays in a string (**Changed**), for example `["*ATest","*BTest"]`. The engine compares the settings as
  text, and two patterns must not read like one pattern with a comma.
- The discovery settings also include `modularity.inferModulePath` and `defaultCharacterEncoding` (**Changed**).
  A test may run in a named module or on the class path, or decode the same bytes differently. Either change
  gives `TEST_DISCOVERY_CHANGED`. Gradle can derive the charset from the launcher. If it differs between
  builds, set `defaultCharacterEncoding = 'UTF-8'` on the test tasks and record again. The plan prints this
  advice when the charset changes. A baseline without these settings needs a fresh recording. Heap limits,
  `maxParallelForks` and `forkEvery` do not select tests. Dependence on timing, memory or shared state across
  tests is outside the model. `TestPropertiesTest` lists the decisions for the public test and fork properties.
- `testGate.comparedSystemProperties` names additional entries of each participating task's
  `systemProperties` to compare (**Changed**, default empty). For example, a build that sets
  `systemProperty 'spring.profiles.active', providers.gradleProperty('profile').get()` can set
  `testGate.comparedSystemProperties = ['spring.profiles.active']`. Each present entry adds
  `systemProperty.<name>` to discovery. Adding, removing or changing a value gives a full run against
  the baseline and fails the task within a build. Values are in clear text in run files, requests,
  baselines and messages. Never name a secret. At info level the plugin lists the other property names
  once per plan or recording, omitting `junit.*` and `org.gradle.*`. This opt-in covers only the task map.
  A value set or overridden elsewhere, for example by an argument file, environment variable, argument
  provider or test code, is outside this comparison.
- `junitOptions` lists each argument that sets a `junit.*` system property, including duplicates (**Changed**).
  The order of sources is `JAVA_TOOL_OPTIONS`, `JDK_JAVA_OPTIONS`, the task's system properties sorted by name,
  its `jvmArgs`, then `_JAVA_OPTIONS`. A file contributes its arguments at the point where it is named.
  The launcher reads `@file` in `JDK_JAVA_OPTIONS` and in the command line. A `-XX:VMOptionsFile=` can also
  occur in a launcher file or in the other variables. A difference in the list gives a full run against
  the baseline and a failed task within a build. The gate does not decide which occurrence wins.
  When the test launcher's JVM version contains `openj9` or the current JVM is the launcher and its name
  contains `OpenJ9`, the plugin also reads `OPENJ9_JAVA_OPTIONS` and `IBM_JAVA_OPTIONS` before the task
  properties. It accepts the [documented blank-delimited form](https://eclipse.dev/openj9/docs/cmdline_specifying/).
  Quotes and backslashes in those two variables and `-Xoptionsfile` on OpenJ9 fail with advice to use
  `systemProperty`. Tests use synthetic variables. Unidentified OpenJ9 installations and VM defaults
  outside these sources are not covered.
- A JVM argument supplied by Gradle is already one argument. The gate joins quoted and unquoted parts in a
  variable or file, keeping the spaces within quotes. Only launcher files have comments and escapes, including a
  backslash inside quotes that continues the argument on the next line. Thus
  `"-Djunit.jupiter.conditions.deactivate=NoCondition, OtherCondition"` keeps both patterns. Unclosed quotes,
  a comment sign inside an unquoted word in a launcher file, and unsupported file expansion fail the step with
  advice to use `systemProperty`. File bytes are compared one for one.
  Only arguments beginning with `-Djunit.` after parsing are kept, with their source. Another option can contain
  that text as data and still leaves nothing in the list, even a digest. The list goes to `run.json`, engine
  requests and `coverage.json`, so keep secrets out of the JUnit properties themselves. A task without these
  options has no `junitOptions` member. The plugin suppresses the engine JVM's startup echoes of the option
  variables. The Java launcher can also print them outside the plugin, for example when starting a test worker.
- Everything in that list that comes from a file or from the environment is read when the tasks run, never when the
  build is configured (**Changed**): `testGatePlan`, the start of a recording, and the other tasks that
  describe the tests (`testGatePreparePart`, `testGateListTests`, `testGateMergeParts`) read it in their task action, after
  the tasks that they depend on, and each participating task reads it again when Gradle asks its conditions and
  directly before and after its tests. So a build from the configuration cache reads the files of that build, and an
  argument file that a task writes is read after its task if these tasks depend on it. In the new checkout of a part the file is
  not there before. A file that the JVM would read and that is not there fails the step with that advice; a file that changed
  after the plan fails the test task. The variables are those of the environment of the build, which the test JVM
  inherits; they are also read through Gradle when the build is configured, so that a build from the configuration
  cache starts anew when one changes.
  Refused, because the plan cannot know them: an argument provider (`CommandLineArgumentProvider`) of a
  participating task that gives a `junit.*` system property or names an argument file (Gradle asks a provider only
  when the tests start; the build fails when the run is planned, or the task fails before its tests, with the class
  of the provider), and a task with its own value of one of the applicable variables (`environment`) if that value or the
  value of the build has such an option or names a file.
  Not read: what a launcher script (`executable`) or a Java agent of the project sets
  inside the JVM, and `junit-platform.properties`. That file is on the class path: in a resource directory of the project
  an edit is a changed file that no test is known to read (a full run, tested with the engine), in a library it
  changes the digest of the library, and which of two such files wins is the order of the class path.
- While recording: our agent is added, `forkEvery` and `maxParallelForks` stay as the user set them, same rules for
  up-to-date and cache. A test task that a condition skips fails the recording.
- `testGate.policy.perCallCallbacks` names the library contracts of section 6. Only name methods whose
  answers are never reused. A wrong entry can hide an affected test. The plugin passes the same sorted,
  distinct entries in `policy.perCallCallbacks` of `plan`, `merge` and `verify` and, only in the test JVMs
  of a recording, as `-Dtestgate.perCallCallbacks` with commas between the entries. The default empty set
  adds nothing. A separate assignment of this recorder property in the task or the JVM options is refused.
  The plugin never sends the toolchain key `policy.perCallCallbacks`, which the engine makes of the entries
  (section 9); the stub engine of the tests of the plugin refuses a request that has it.
  Who refuses a malformed entry (**Changed**): in a gate run the engine, when the run is planned and so before
  any test, with its configuration error. In a recording the engine gets the entries only with `merge`, after
  the tests, and the recorder gets them as one text in which a comma inside an entry would make two. So the
  plugin checks each entry with the rule of section 9 when the task graph of a recording is ready, and fails
  the build before a test runs (`testGate.policy.perCallCallbacks has the entry '...'`).
  Tested with the engine and the recorder, end to end, on a Spring Boot project whose two test classes share
  a context (`RealEngineCallbacksTest`): a method of a bean that a type of Spring declares and that is
  listed is not in the boot set of the baseline, its edit is `SCOPED` with the one test class that called
  it, and that test fails; another list and no list are `FULL` with `TOOLCHAIN_MISMATCH` alone; an entry
  that is no name fails `testGatePlan` with the line of the engine and leaves no plan; and recorded without
  the entry, the same method is in the boot set, the same edit is `FULL` with `BOOT_METHOD_CHANGED`, and a
  list that is added afterwards is `FULL` with `TOOLCHAIN_MISMATCH`.
- Results under another name or in another task (**New**, tests only). Two rules of section 9 depend on what a
  test task of Gradle writes into its reports, so the plugin runs them with the engine and the recorder
  (`RealEngineResultsTest`, with the Gradle version of the build that runs the tests):
  - Two test classes inherit a `@Nested` class, and one of them has no test of its own. The recording is accepted,
    with both in the inventory. An edit of a class that only the recording links to one of them is `SCOPED` with
    that one alone. The run passes, and its receipt is accepted once the edit is committed. A failing test of the first
    class is `TEST_FAILED` for that class, and a failing inherited test for both. The test class reaches the edited
    class by a name that it puts together while it runs: with a reference in the source of one subclass the graph
    selects all subclasses (`DEPENDENCY_CHANGED`).
  - A class whose only test is a `@TestFactory` without tests is recorded, selected, and verified, with Gradle 9.0.0,
    which writes no report for it, and with 9.9.4.
  - If the test owners of a task are gone when `testGateVerify` starts, it fails with `TEST_OWNERS`, there is no
    receipt, and the message does not point to one (**Changed**: it did).
  - Two test tasks share their classes and split them by tag, and the baseline was recorded on a commit. A class
    that gets the tag of the other task is `FULL` with `TEST_WEAKENED` alone and has no result in its old task. The
    run passes with a notice of the engine about the class, and its receipt is accepted once the edit is committed.
    If the task of the new tag does not run it, the run fails with `TEST_NOT_EXECUTED` for the class.
  - Two test tasks split their classes by tag, and a class of each inherits the same `@Nested` class; the one of
    the second task has no test of its own. After a typing error in its tag no task runs it, while the other class
    still runs the nested class. Gradle finds nothing wrong, and the gate fails with `TEST_NOT_EXECUTED` for the
    class. With the tag of the baseline the same build passes.
- Suites (**New**, tests only: `RealEngineSuitesTest`, with the engine and the recorder). A suite class of the JUnit
  Platform and one of JUnit 4, each with two member classes. If the members run on their own as well, the inventory has
  all three classes, an edit of a class that only the recording links to one member selects this member and the suite,
  the file of the task has the results of both ways, the receipt is accepted, and a failing member fails the run for
  the member and for the suite. If the task includes only the suite, the inventory, the plan, and the failure have the
  suite alone. The same holds for a suite of the JUnit Platform with two specifications of Spock and a class of
  Jupiter, where the only link to the edited class is the initializer of a `@Shared` field. A JUnit 4 suite cannot run a
  specification of Spock 2: the specification has no runner of JUnit 4, and the suite leaves it out (tried by hand with
  Spock 2.4 and JUnit 4.13.2, no test). A suite with nothing else is then a test of its own without a class, and
  `testGateMergeCoverage` refuses the recording.
- Retries (**New**, tests only: `RealEngineRetriesTest`, with the engine, the recorder, and the test retry plugin
  1.6.6). A test that fails and passes in its retry counts once in the baseline, a gate run without a failure passes,
  and a gate run with the same failure and retry is `TEST_FAILED`. A recording in which the retry repeats a
  parameterized method, and so an invocation that had passed, is refused, and the next one without a failure is accepted.
- A recorded test JVM gets `-Djunit.jupiter.execution.parallel.enabled=false`, because test classes that run at the same
  time in one JVM make a recording `uncertain`. It is a JVM option after the system properties of the task, and the last
  argument provider, added directly before the tests start. So it goes before a value in the build script and in
  `junit-platform.properties` (another provider may not set such a property), and it is not among the compared
  settings: a gate run runs the tests as the project configures them and finds the settings of the recording
  unchanged. The task prints one line about it. What decides in the end is what the test JVM does: code in that JVM
  that turns parallel execution on again (a launcher session listener that sets the system property, for example) is
  not prevented here, and the recorder then reports the overlap and the recording fails.
  Other test engines (Spock with `runner.parallel`) are not changed: their recording fails if test classes overlap, and
  the failure of
  `testGateMergeCoverage` says how to turn parallel execution off while `testgate.record` is set.
  Known limit: a test that runs only while parallel execution of Jupiter is on, for example with
  `@EnabledIfSystemProperty` on that property, is skipped in a recording. The baseline has no coverage of it, so a
  change that only this test would catch does not select it.
- `-x` on a task that the plan or the recording needs, such as `compileJava`, fails the build when the task graph is
  ready, and so does `-x` on a participating `Test` task, in a gate run and in a recording (**Changed**: a gate run
  left an excluded test task to `testGateVerify`). `The test gate needs :test, which -x excludes.`
  What a task depends on comes from the task graph (**Changed**): Gradle 9.4.1 and 9.9.4, unlike 9.0.0,
  refuse to look up `dependsOn ':other:task'` or `builtBy(':other:task')` when the task graph is ready, and the build
  failed with `State of build ':' should not be in state Finished`. Gradle documents these dependencies as a part of
  the graph. That an excluded task is among them is only what 9.0.0, 9.4.1, and 9.9.4 do, which a test checks; so the
  plugin asks the task itself as well where Gradle allows it.
- `testGateVerify` and `-PtestGateCollect=true` in one build fail, and so does `testGateMergeCoverage` without the property.
  The tasks of a split recording and what they exclude are in section 12 (**New**), those of a gate run in parts in section 13.
- `testGate.mode` defaults to the Gradle property `testGateMode` (`-PtestGateMode=shadow`, or
  `ORG_GRADLE_PROJECT_testGateMode` in the environment), and without it to `authoritative`. So the mode can change
  without an edit of a build file, which is a reason for a full run. A build script that sets another mode than the
  property fails the build.
- The plugin checks the globs of `alwaysFullRun.paths`, `ignored`, and `sourceReadingTests`, and that every canary and
  source-reading test is a class that a participating task looks at, and names the option in the failure. The engine
  checks them again, and alone knows the ids for `disabledRules`.
  A glob is rejected if it is blank, starts or ends with white space, starts or ends with `/`, contains `//`, has a
  path segment that is `.` or `..` (**Changed**: also inside the path, where `src/./main/**` was accepted and matched
  nothing), or uses one of `? { } [ ] \ !`. [`glob-cases.json`](glob-cases.json) lists globs that are accepted and
  globs that are rejected. The tests of the plugin run the check of the plugin and that of the engine (`Glob.of`)
  against that table.
- `testGateCheckReceipt` asks the engine (`check-receipt`) whether a run receipt covers a release: `--receipt` and
  `--selection` (default: where `testGateVerify` and `testGatePlan` write, relative paths from the project directory),
  `--require-hmac` (key only from `TEST_GATE_SEAL_KEY`), `--commit` (default: the commit that is checked out),
  `--allow-dirty`, and `--accept-mode` (repeatable; default `authoritative` and `preflight`, not `shadow`).
  `--commit` takes the full id of a commit, 40 hexadecimal digits or 64 with SHA-256 (**Changed**). The plugin does
  not resolve a short id, a branch, or a tag: it fails and says how to get the full id, because such a name can
  stand for another commit by the time of the release. An empty value fails, too. The task depends on nothing,
  so it does not compile, plan, run tests, or delete; it is never up to date, does not turn the gate on, and in one
  build with `testGateVerify` it runs after it. A missing receipt or plan fails in the plugin, so `RECEIPT_MISSING` of
  the engine is not reached through the task. Tested against the engine (**Changed**): a receipt that is accepted,
  twice from the configuration cache, with a plain and with a keyed seal, and `RECEIPT_NOT_KEYED`, `RECEIPT_COMMIT`,
  `RECEIPT_MODE`, `RECEIPT_UNREADABLE`, `RECEIPT_TYPE`, `PLAN_MISMATCH`, `RECEIPT_DIRTY` with `--allow-dirty`,
  `RECEIPT_NOT_PASSED`, and in a build of two projects `RECEIPT_PROJECT`. `RECEIPT_SEAL` is tested in the engine
  only. The stub of the other tests follows the same specification (`head` and `allowDirty` may be absent or `null`,
  one line `<CODE>: <sentence>` per problem).
  A receipt covers only the participating tasks of its plan (**Changed**). Removing a task with baseline
  results gives `TEST_TASK_MISSING` and a full run of the remaining tasks. A new task with tests and no baseline
  inventory gives `NEW_TEST_TASK`. A full run can pass with a smaller task set. Before acceptance,
  `testGateCheckReceipt` requires every participating test task configured in the checking project to be
  in the checked plan. It names any missing paths. Extra paths in the plan are allowed. After acceptance,
  `testGateCheckReceipt` prints the sorted task paths from `selectedTests` of the checked plan, including
  tasks with no selected classes. It uses one temporary copy for the check and the list, since the original
  plan can change during the check. The receipt binds that plan by digest. The inventory alone omits tasks
  without reports. The release build must configure every required suite. It cannot detect a task omitted
  from both builds or prove that tasks with the same path have the same settings.
- `testGatePlan` sends `testClasspath` (section 6 rule 3): for each participating test task the absolute paths of
  the files and directories of its runtime class path, in order (**Changed**). The keys are the test tasks of the
  request. The class path is read when the plan runs, after the tasks that build it, and nothing of it is stored
  when the build is configured. A library annotation on a changed test class is thus read from the library, and
  the run stays scoped if no framework type is behind it; an annotation that is on the compile class path only
  cannot be read and gives a full run (`FRAMEWORK_CLASS_CHANGED`).
- The plugin reads of a plan only the members that it needs (`planId`, `decision`, `selectedTests`, `escalations`)
  and nothing of a receipt. The engine owns `sourceFiles` of the baseline, `sourceFilesSha256`, the
  `localFiles` map, `seal` and `ignoredChanges` of the plan. The plugin passes on the extra summary
  line for ignored changes and the `SEAL_CHANGED` failure (sections 5 and 9).
  `output` of a request is an absolute, normalized path that no other member of the
  request has; the stub engine of the tests of the plugin refuses every request that breaks this.
- The toolchain that the engine gets has `gradle`, `os`, `arch`, and `plugin`, and no Java (**Changed**); the engine
  adds the key of the recording policy itself (section 9). The Java
  that runs the tests of a task, its runtime version and vendor, is the entry `java` of the discovery settings of
  that task, read when the tasks run. So another Java, or another vendor of the same version, has one reason,
  `TEST_DISCOVERY_CHANGED` with the name of the task, and no longer `TOOLCHAIN_MISMATCH` as well. The run is a
  full run in both cases, and `verify` compares it with the baseline in both (section 5, readable and trusted).
  Tested with the engine: a test of the baseline that the other Java leaves out fails the gate with `NEW_SKIP`,
  and the only reason of the plan is `TEST_DISCOVERY_CHANGED`. Two tasks that exchange their Java run everything,
  and a task with a new name keeps the baseline usable, as before.
  A baseline of an earlier version of the plugin has `java` in its toolchain, which gives one full run
  (`TOOLCHAIN_MISMATCH`) and then needs a new baseline.
- A configuration error of the engine (exit code 4, any command) fails the task with the one line that the engine
  wrote, `Configuration error (<option>): <message>`, and nothing else (**Changed**). For the other codes apart from 2,
  what the engine said comes first and a line with the exit code follows.
- A `JvmTestSuite` gets the project as a jar, and the tests use that jar, in its place on the class path, in a
  recording as in a gate run (**Changed**: a recording no longer puts the class directories there). The recorder
  knows a class of the project by its name and its bytes in the class directories, wherever it is loaded from; the
  recorder is the last entry of the class path.
  The class entries of the jar must be the compiled classes of its source set (**Changed**): every class file of the
  class directories is in the jar once and with the same bytes (SHA-256), and the jar has no other class and no class
  below `META-INF/versions/`. Otherwise the run fails with the names of up to five entries, when it is planned or
  when the recording starts, and again before and after the tests: the graph and the recorder know the code of the
  project by its class directories, so the tests would run other code than the gate reasons about. A jar that is
  expected and not there fails in the same way.
  Everything else in the jar is allowed and is part of the class path that is compared with the baseline, as described
  above: a manifest, `LICENSE`, `NOTICE`, an index, a filtered or left out resource. A change there is a full run
  (`TEST_CLASSPATH_CHANGED`, with the name of the entry, for example `app.jar!META-INF/MANIFEST.MF`).
  A value in the jar that is different in every build, such as a build time or a commit in the manifest, makes every
  run a full run, and the reason names the entry. The usual remedy is to add such values only to the archive that is
  released (in a release build, or in `bootJar` and not in `jar`), or to give the test task
  `sourceSets.main.output` in the place of the jar.
  Tested with the engine: a suite on the jar gets complete coverage and is selected by method, also a
  `@SpringBootTest` suite on Spring Boot 4.1.4, and a build with several projects with a license and a notice in every jar.
  Any other archive that this build makes of the project fails the recording if it is on the class path of a recorded
  task. Only archive tasks of the task graph are looked at, so none is configured that would not run.
- `testGateTools` and `testGateRuntime` are resolved through detached configurations, so that plugins which align versions in
  all configurations cannot change them. A gate run does not resolve `testGateRuntime`.
- Only the JUnit Platform is supported. Another framework, `testDefinitionDirs`, and `dryRun` fail the build when the task
  graph is ready. A shared report directory is no failure any more (**Changed**).
- A plugin that replaces the test executer of the task is covered as far as one is tested: `org.gradle.test-retry`
  1.6.6, which sets its own executer, runs retries within the selection in a gate run. Executers of products that need
  an account (Develocity test distribution and predictive selection) are not tested, and nothing is claimed for them.
- The JVM that runs Gradle must be Java 21 or later. The published plugin declares that (`org.gradle.jvm.version`), so
  Gradle refuses an older JVM by name when it resolves the plugin. The engine runs on a toolchain of the same Java
  version as Gradle.
- Production configurations and archives are identical with and without the plugin.
- The source and resource directories that the plugin names in a request are those of the source sets: of the
  production code, and of every participating test task, with the directories that a build adds to a source set,
  also a directory of generated sources or resources below the build directory. The engine compares every file
  below them with the baseline (section 5), so these directories decide what is compared. Tested with the engine,
  end to end (**Changed**):
  a file in `src/test/resources`, a directory that Git ignores as a whole, that changes or is deleted is a full
  run (`UNMAPPED_FILE`, with advice about `policy.ignored`), it is in `localFiles` of the plan, and
  `testGateCheckReceipt` names it;
  a baseline that was recorded with `\n` stays `SCOPED` with nothing selected in a clone with
  `core.autocrlf=true`, where every source file and the committed baseline have `\r\n`, and an edit there selects
  its tests;
  a test class that moves to the source set of another suite gives a full run that passes (`TEST_WEAKENED`), and
  the same move with the test disabled fails with `NEW_SKIP`;
  sources that a task generates below `build/` with a new time in a comment in every build change nothing, other
  code in a generated production source selects the test of that code, which fails, and a generated test with a
  weaker assertion is `TEST_WEAKENED`.
  With `springBoot { buildInfo() }` at its defaults, the plan stays `SCOPED` across builds with different
  timestamps (section 5). Adding another property gives `FULL` with `POLICY_PATH`.
- One project per gate. The projects that its test tasks use are covered too, and changed source files of projects that they have nothing to do
  with are left out (**Changed**, section 14). Every other change outside of the project is unmapped and escalates. A changed jar of an
  included build outside of the repository is `TEST_CLASSPATH_CHANGED`. Gate files of an included build count as changes.

## 11. Conventions for this repository

- **Languages: what we ship is Java, Groovy, and Gradle (Groovy DSL) only.** That covers the published modules, their tests,
  the fixtures, the proof harness, and the build logic. Documentation, the website, and repository tooling are outside this rule
  and use the same setup as Triumph Reload (Antora, the Node based site generator). The repository checks are the Gradle tasks
  `checkDashes`, `checkLanguages`, and `checkCentral` of `build-logic`.
  Projects that use the plugin may contain Kotlin: its classes map to `.kt` files like those of any JVM language. Kotlin tests have
  no source-level verifier, so every edit of an existing Kotlin test file is in `editedTests` (shown as a warning by default, or
  escalated as `TEST_WEAKENED` with `enforceAppendOnlyTestEdits = true`). We test the mapping without Kotlin code, with generated classes, and
  no fixture application covers Kotlin.
- No em or en dashes anywhere. Published code is Java. Four spaces. Comments only where the code cannot say it.
- Tests assert behavior with real inputs (compiled classes, real Git repositories), not mocks of our own types.
- `test-gate-fixtures/` holds standalone builds that resolve the plugins from a local Maven repository in
  `build/test-maven-repo`; they are never part of the root build's class path.
- Text files LF, JSON canonical, paths with forward slashes and relative to the repository root.
- Never claim more than what a test in this repository proves.

## 12. Split recordings (**Implemented**, proof not complete)

A recording with `testGateMergeCoverage` happens in one build. A suite that is spread over several Gradle builds, in other
checkouts, is recorded in parts. The proof list at the end of this section says what tests show and what is open.

- **The gate is told which classes a part has, and applies that itself.** With `--tests` nobody could tell a class without
  tests from one that no build ran. With an assignment, completeness is a comparison of sets.
- **Each part is checked completely where it ran.** Only there are the class files, the pages, the reports, and the test JVMs
  that belong together. The result is a partial `coverage.json`, with names that mean the same in every checkout.
- **A part proves nothing alone.** Only the last step, which has the list of what had to run, writes a baseline.

**1. The list.** `testGateListTests` writes `build/test-gate/tests.json`: a new `recordingId`, the commit, and for each
participating task the test classes of the head graph, those that may be tests included, without those that the
patterns leave out. The orchestrator divides the list. How it packs, orders, and dispatches is its own business. The working
tree must be clean. The list has no seal: `testGateMergeParts` makes the lists again and compares them, and only the
`recordingId` is taken from the file.

**2. A part file** is written by the orchestrator, one for each build:

```json
{"schemaVersion": 1, "recordingId": "<of tests.json>", "tests": {":integrationTest": ["p.CartSpec", "p.OrderSpec"], ":test": "*"}}
```

`"*"` is all of a task, unfiltered. A task that is not named gets nothing. A class twice, a task that does not take part, a class
that the list of this checkout does not have, an empty list, a file that names no task (`{}`), and an unknown member are refused.
One file is for one Gradle project. Like `tests.json` and the parts, it must lie outside of the checkout or in a place that Git
ignores, such as `build/`: another file makes the working tree dirty.

**3. Recording a part:** `testGateRecordPart -PtestGateCollect=true -PtestGatePart=<part file>`, output in
`build/test-gate/part/`. Rules on top of those of a recording:

- The part file is read once, by the engine (`start-part`) for `testGatePrepareRecording`, before any test. A wrong file and a dirty
  working tree stop the build there.  What it says is in the state of the run from then on, and everything later
  uses that: the filter, the comparison of the candidates after the tests, and the result. A part file that is replaced meanwhile
  changes nothing. The state itself must not change (section 10).
- A task runs its assigned classes, and also **every candidate that the list does not have**. Such a class is a helper as far
  as the graph knows, so it has no result and costs nothing. If an engine finds tests in it that the graph does not know, it has a
  result without an assignment, and the part is refused with the advice to give the whole task to one part (`"*"`).
  A nested class belongs to the longest name of the list that encloses it.
- The recording has an id that starts with `part-`, and with it every marker and every file with the test owners that the test
  tasks leave. The engine refuses them for a complete recording, and refuses other ones for a part, also the marker of a task
  that the part has nothing of. So the evidence of a part
  makes no baseline, also if a request does not say that it is one.
- A task without an assignment does not run, but compares its setup, as in a gate run. An assigned class may turn out to
  have no tests, as in a complete recording. So a part turns `failOnNoDiscoveredTests` off, and `failOnNoMatchingTests` for
  a task of which it has only some classes. An assigned task that had candidates when the recording started and that did not finish
  is refused, whatever is on the disk afterwards. A part without any test JVM has no shards, and needs none: the test owners say how many there were (section 9). `testGateMergeParts` makes up for the two settings: rule 7 below.
- `testGateRecordPart` makes the checks of `merge` for the assigned tasks, against the class files, the pages, and the graph of
  this checkout. A failed, uncertain, or incomplete part ends here, so the orchestrator can repeat that part alone.
- The output is `coverage.json` (the baseline that `merge` would write, for the assigned classes only) and `part.json`: schema version, type
  `PART`, `recordingId`, an own id for this attempt (`attemptId`, the id of the recording in that build), commit, the digest of the graph as a baseline would have it, the toolchain with the
  recording policy, the setups of all tasks (they are in `coverage.json`), the candidates of each task as a digest, the assignment, the tasks in which any test had a result (`testsFound`), the digest of
  `coverage.json`, and a seal as a receipt has. `part.json` is written last, after the old files were deleted at the start (section 10).

**4. The baseline:** `testGateMergeParts -PtestGateTests=<tests.json> -PtestGateParts=<directory with one directory for each
part>`, in a clean checkout of the same commit. It compiles, builds the graph, describes the setup of each task, runs
no test, and refuses unless all of this holds:

1. `tests.json` is for `HEAD`, and its lists are those that this checkout makes itself. The working tree is clean.
2. Every entry of the directory is a directory with exactly the two files. Each seal and digest is right, and with
   `TEST_GATE_SEAL_KEY` a part that is not sealed with this key is refused. No link is followed, and the directory itself is none.
3. Each part has the `recordingId` of the list. The id is new for each recording, so a part that an earlier one left at the same commit
   is refused. No two parts have the same id of an attempt.
4. Each part has the commit, the graph digest, the toolchain, the setups, the candidates, and the digests of the source files that this checkout
   has. The graph digests decide what a later plan sees as a change, so equal graphs are enough: the raw bytes of a class may
   differ by what the graph leaves out.
5. Each class of the list is assigned exactly once for its task. A class in no part or in two is named, and so is `"*"` next to
   another assignment. A task with candidates but without a test in the list has to be given to one part as `"*"`. A task
   without candidates can be given like that or be left out.
6. No part has a result of a class that it was not assigned.
7. A task in which no part found a test is refused if Gradle would fail it for that in a recording in one build. The setting is
   `filter.failOnNoMatchingTests` if the task has an include or an exclude pattern in its filter, and otherwise
   `failOnNoDiscoveredTests` if it has no tags. The message names the one that decides. The two count different things, as Gradle
   does: a test with a result, a skipped one included, for the first one (`testsFound` of the parts), and anything in the
   inventory for the second one, also a factory that made no test.

The baseline is the union, with the task as part of every key that has it today: `bootMethods` by task and class, `initialized`,
`contextTests`, `compilingTests`, and the coverage over all parts, and each class of the inventory from its one part. It is written as
`merge` writes it, in the same format.

**The kinds of run exclude each other.** `testGateVerify`, a recording with `testGateMergeCoverage`, `testGateRecordPart`, and `testGateMergeParts` do not
work together for one project in one build, and `-PtestGatePart` without `testGateRecordPart` or `testGateRunPart` (section 13) fails.
`testGateMergeParts` also refuses `-PtestGateCollect=true`. The property `testGatePart` is one for the whole build. A project
that the build does nothing with accepts it if `testGateRecordPart` of another project is planned. With isolated projects it cannot look
there and accepts it, and nothing of the gate runs in it then.

Two projects of one build can do only one mix: `testGateVerify` of one and `testGateMergeParts` of the other. The
two properties make every other mix fail. This one is allowed, because neither run can be evidence for the other or change its
result, **as long as each project has its own build directory and its own baseline files**, as it has by default. Then the state of
the run is its own too, and `testGateMergeParts` runs no test and
writes nothing but the baseline of its own project, which is no change for another one (`otherGateFiles`, section 9).
A build script that gives two projects one build directory, or one baseline, takes that away. The gate does not check it.
A check over the whole build would also not work with isolated projects.

**What a split changes in a recording.** The union has what happened in the parts, and nothing else. A test JVM pauses, resumes, or
evicts a context only if other test classes run in the same JVM, and a static initializer credits the code that it calls to the
class that came first. So the division has an effect, as the division over the test JVMs of one task (`maxParallelForks`) has
one already. A recording speaks for runs that are divided like it. Record with the division that the complete run has, and record
again when it changes. Two known consequences: a method that ran at startup only because two classes shared a JVM
is missing if they are apart; and a class that reads a value which another class made the initializer compute has no hit on the code
behind it, with `policy.bodyChanges = 'recorded'`.

**Not covered.** Two halves of one test class in different parts. Parts from another operating system, Java, or library version, or from
checkouts with other line endings: the toolchain, the setups, the source files, or the graphs differ, and the part is refused with the difference. A setup with
an absolute path in a JUnit option or a compared system property differs between directories: use a relative one. A link
that somebody puts in the place of a file of a part, or of its directory, between the check and the opening of the file: each
directory and file is checked before it is read, and Java has no portable way to open a path without following links on the
way to it. That needs somebody who does it on purpose at that moment, and the digests and the seal still have to be right. Code
that a test runs in a JVM of its own, which no recording sees: such a test belongs into `policy.canaries`.

**A gate run in parts** is in section 13.

**Proof that is needed.** "Engine" is `SplitRecordingTest`, which gives the engine the files that a test JVM and Gradle would leave.
"Plugin" is `RealEngineSplitRecordingTest` and `RealEngineRecordPartTest` (plugin, engine, and recorder on a small JUnit project), and
`SplitRecordingRulesTest` (command lines). All copies of the checkout were on one machine.

Shown:

- A recording in one build and one in three parts, from copies of the checkout in different directories, give the same three
  files, byte for byte, also with the jar of the project on the class path of a suite. A plan from the parts selects the test
  that uses the changed class, and that test fails (engine, plugin). Only in the plugin test does nothing but the recording connect the
  two: there the test reaches the class by a name that it puts together.
- The union has the boot methods, the class initializers, and the context tests of each part, also if two parts have different
  methods of one class in one task (engine).
- A suite apart from its member, a part in which all tests are excluded by tags, and a task without classes, also as the only one of a part (plugin). One class in two tasks
  (engine, plugin).
- Refused by the last step: a class in no part, a class in two, another commit, a dirty tree, another library, another Java, a changed, a
  missing, and an additional file in a part, a part of an earlier recording of the same commit, the same part twice, a link to a directory, a
  link to a file (this test is skipped where the user cannot create symbolic links), and a wrong key (engine). A class in no part also in the plugin, and
  a task in which no part found a test, for each of the two settings. A factory that made no test is enough for
  `failOnNoDiscoveredTests` and not for `filter.failOnNoMatchingTests` (engine, plugin), as in a recording in one build (plugin).
- Refused by the engine: the evidence of a part for a complete recording and the other way around, `null` for `part`, and an assigned
  task that did not finish and whose class files are gone. The same for the marker of a complete recording at a task that the
  part has nothing of, a task that is missing in `junitXml`, `testOwners`, `executions`, or `candidates`, and an empty list of
  candidates for a task with a test. A wrong request leaves no receipt of an earlier part.
- A lost shard is refused although every test of the task was skipped, for a part and for a complete recording: with an empty
  directory and without one (engine), and all of them or one of two (plugin). No test makes a directory that cannot be read.
- A build that fails while it compiles, or before its first task, leaves no files of an earlier part (plugin).
- Refused where the part runs: a state of the run that changed after the tests (plugin), a class with tests that the graph does not know, a failed test, a killed test JVM, and a task that is disabled
  or gets another class path although the part has nothing of it (plugin).
- A part file that is replaced after the start changes nothing, and one with other content works from the configuration cache (plugin).
- Each pair of kinds of run in one project is refused, and in two projects each pair except `testGateVerify` with
  `testGateMergeParts`. These two pass together, and the baseline is the one of a recording in one build (plugin).

Open:

- A plan from the parts leaves out no test that catches a mutant of the Spring Boot and Grails catalogs. No test records a Spring
  Boot or a Grails application in parts yet.
- Pages that are compiled at run time are translated in each checkout.
- Parts from different machines.

## 13. A gate run in parts (**Implemented**, proof not complete)

One plan, its tests in several builds of other checkouts, and one verdict at the end that decides like `testGateVerify`.

- **One plan for all.** No part selects anything. Each part shows that its checkout is the one of the plan.
- **A part reports, the last step decides.** Only the last step knows what had to run. It gives the results of all parts to
  the `RunVerifier` of a run in one build, so there is no second set of rules for a verdict.
- **Each try leaves a file.** The gate writes it before the first test, into a directory outside of the checkout, and never
  deletes it. A repeated part adds a file and replaces none.

What this protects against is mistakes and stale state, and nobody who forges files. With `TEST_GATE_SEAL_KEY` every file has a
seal with that key; without one, a seal shows damage only.

**The steps.** `<dir>` is a directory for one run, outside of the checkout or ignored by Git. A relative path is relative to the
project directory.

| Step | Command | Does |
|---|---|---|
| Start | `testGateStartParts -PtestGateRun=<dir>` | plans, writes `<dir>/plan.json`, prints the id of the run |
| Part, in each checkout | `testGateRunPart -PtestGateRun=<dir> -PtestGatePart=<part file>` | runs the tests of the part, writes `<dir>/part-<uuid>.json` |
| Verdict | `testGateVerifyParts -PtestGateRun=<dir> -PtestGateRunId=<id> [-PtestGateUnfinished=<attemptId>,...]` | runs no test, writes `receipt.json` and `selection.json` |

The mode and the other properties of the plan (`testGateMode`, `testGateForceFull`) belong to the start **and** to the verdict. A part
takes them from the plan. The orchestrator divides `tests` of `plan.json`, as for a recording, and copies `<dir>` between machines.
The **part file** is the one of section 12, with the `recordingId` of `plan.json`, so a file for a recording or for another run is refused.
The orchestrator keeps the id of the run apart from the directory: only so the last step can tell that it got the directory of an
older run of the same commit.

### Files

The directory has these files and nothing else. A link is none of them. Each file is written below `<dir>/staging/` and then moved to its name
in one step. There is no other way: a file system that cannot do that is refused, at the start of a part and not after its
tests. What a killed build left in `staging/` is never read.

A try takes its name before it writes: it creates `staging/<name>.reserved`, which only one build can do, and refuses if that file or the file of the
try exists. So `start-part` with the id of an earlier try never replaces its result. The plugin gives each try a new UUID.

**`plan.json`**, sealed: `schemaVersion`, `type` `GATE_PLAN`, `recordingId` (the `planId`; the name is the one of the part file), `commitSha`,
`tests` (what has to be given), `selection` (the complete `selection.json`), `testTasks` (the setups), and `candidates` (a digest for each task, as in `part.json`).
`tests` are the `selectedTests` without `notLookedAt` (section 9): no part could run one of those, and the last step judges
them as a run in one build does. Reading the file fails unless `recordingId`, `commitSha`, and `tests` agree with `selection`.

**`part-<uuid>.json`**, one for each try, sealed. The name is its `attemptId`.

| Member | Written |
|---|---|
| `schemaVersion`, `type` `GATE_PART`, `recordingId`, `attemptId`, `planSha256` (of the bytes of `plan.json`), `tests` | before the first test |
| `earlier`: the names of all files of parts that were in the directory at the start | before the first test |
| `state`: `STARTED`, at the end `FINISHED` | twice |
| `executed`: the test tasks that left the execution marker of this try | at the end |
| `results`: task to test class to its counts, in the form of `inventory` in `coverage.json` | at the end |
| `failedOutsideTests`: task to the classes with a failure that belongs to no test, such as one in `@BeforeAll` | at the end |

`FINISHED` says that every check of the part passed. A failed **test** is a result and no failed check.
There is no `coverage.json`, because a gate run records nothing.

### The tasks

**`testGateStartParts`** depends on `testGatePlan`, and the command `plan` itself writes `plan.json` (`startRun`, section 9). It needs a clean
working tree and a directory that is empty or missing. `testGatePlan` is no preview here: it deletes the receipt of the last run.
It leaves the reports, because no test runs in this build. A `SCOPED` plan without a test for any part starts no run and writes no `plan.json`. The user then runs `testGateVerify` in one
build, which still lets every task compare its setup.

**`testGateRunPart`** builds the graph. `testGatePreparePart`, which has no description, describes the setups and lets the engine compare them (`start-part` with
`run`). The engine writes the `STARTED` file, and what the part has goes into the state of the run. From there on it is a gate run without a
recorder: failures do not stop the tests, and every task compares its setup, also one that the part gives nothing.
The markers and the test owners have the `attemptId`, so `testGateVerify` refuses them as `STALE_EXECUTION`.
A test task runs only if the state of the run has the `attemptId` that `testGatePreparePart` started in this build. The state of an earlier part, which a disabled
`testGatePreparePart` leaves, stops it before its tests.

- With a `SCOPED` plan the part runs its classes and no other one. `"*"` stands for the selected classes of the task, and the file of the
  try names them. If the plan selected none in all tasks of the part file, there is nothing to run, which is a configuration error.
- With a `FULL` plan it is as in a recording: also every candidate runs that the list does not have, and `"*"` is the unfiltered task.
- With a failed test the build fails **after** the file is written. A green build says that it is no verdict either.
- If `testGateRunPart` itself does not run, the build fails, as a gate run does without `testGateVerify` (section 10).

**`testGateVerifyParts`** depends on `testGatePlan`, which makes the plan **again** (`repeatRun`), and writes the receipt of `testGateVerify`, at the
same place. If a build script gives it a `receiptFile` of its own, every build of a run in parts deletes both at its start (section 10). It needs the baseline and the history of Git, as the start does. The clones of the parts need neither: a part is
compared with `HEAD` only, so a shallow clone is enough.

**What excludes what.** These three and the four kinds of section 12 exclude each other for one project in one build, and all three exclude
`-PtestGateCollect=true`. Each needs its properties, and each of `testGateRun`, `testGateRunId`, `testGateUnfinished`, and `testGatePart` fails
in a build that has no task for it. As in section 12, the properties are for the whole build, and a project that the build does
nothing with accepts them if another project uses them. A run is for one project.

### What is checked

**A. Before the tests of a part.** Any difference stops the build, and there is no file of a try:

1. The directory has only its files. `plan.json` has a valid seal, with the key if there is one.
2. The project, `HEAD`, a clean working tree, `sourceFilesSha256`, `localFiles`, `headGraphSha256`, and the toolchain are those of the
   plan. So a checkout with other line endings, or with another ignored file in a source directory, is refused.
3. The setups and the candidates of **all** tasks are those of the plan. The message names the option or the library.
4. The part file is for this plan and names only tasks and classes of `tests`, each once.

**B. After the tests of a part.** Any problem leaves the file at `STARTED`, and the build fails:

1. The file of the try is the one of this start, and not finished. Every task compared its setup.
2. No. 1 and 2 of list A still hold, apart from the other files in the directory.
3. Every execution marker has the `attemptId`, and none is of a task that the part has nothing of. The results agree with the test
   owners, as in `verify`, and no task has results without a marker.
4. There is no result of a class that the part was not given. With a `FULL` plan, a class with tests that the plan does not know is refused with the
   advice to give the whole task to one part (`"*"`), as in a recording.

An assigned task without a marker is no problem **here**. It is missing in `executed`, and the last step says `TASK_NOT_EXECUTED`: a task counts as
executed only if every counted try that has something of it has it in `executed`. The last step demands that of each task in `tasksToFinish` of the plan, as
`verify` does (section 9).

**C. The last step.** It refuses without a receipt, and names everything that is wrong:

1. The id of the run is the one of `plan.json`.
2. The plan made now is the one of `plan.json`: every member of `selection`, compared as parsed values, without `planId` and with the code and the
   subject of each reason only, because its text can name a path of the machine. The setups and the candidates, too. So nobody takes a test out of `plan.json`, also
   without a key, and a forgotten property or a new baseline is noticed. The kill-switch in this second plan is the one of the
   first (the reason `KILLSWITCH_ACTIVE` in `plan.json`), and not the one of now.
3. The directory has only its files. Each seal is right, each file has the name of its `attemptId`, and belongs to this `plan.json` by `recordingId`
   and `planSha256`. List B, no. 3 and 4, holds for what is in it. A file that cannot be read is one of the problems, and the other files are still looked at.
4. Every name in an `earlier` is there. A missing one is a try that somebody left out.
5. No try is `STARTED`. Its build may still run, or the file was copied too early. For a build that broke off, the user says so with
   `-PtestGateUnfinished=<attemptId>`. An id that is no unfinished try of this directory is refused.
6. Finished files with the **same** `tests` are tries of one part. Between different parts, each class is given exactly once. With a `FULL` plan, a
   task that has candidates and no class in `tests` is given to one part as `"*"`.

Then it takes one try of each part (below), unites the results, and calls the `RunVerifier` with the original plan. `HEAD_CHANGED`,
`BASELINE_CHANGED`, `TEST_NOT_EXECUTED`, `FEWER_TESTS`, `TEST_FAILED`, and the rest have their meaning of section 9.
A kill-switch that somebody else tripped since the start fails a `SCOPED` run with `KILLSWITCH_ACTIVE`, as in one build. Both ways to a
verdict look at the switch after they have read everything else, so one that trips meanwhile counts.

The **receipt** has the type `RUN`, the `planId` of the start, and one more member, `parts`: each try with `attemptId`, `state`, `counted`,
`tests`, and `failed` (its classes with a failure). `selection.json` becomes the original plan, so `testGateCheckReceipt` works as after a run in one build. It prints the number of parts, and
a note for each failure that a repeat made good and for each try that did not finish.

**Nothing becomes `FULL` later.** Only the plan decides that. When a part or the last step refuses, there is no receipt. A kill-switch
that the last step trips makes the next plan `FULL`.

### A repeated part

| What | Which tries count |
|---|---|
| `TEST_FAILED`, and what the baseline owes | one try of each part |
| `MISSED_FAILURE` | **all** finished tries. The run does not pass, and the switch trips (`tripOnMissedFailure`), also if the test passed later |
| `infrastructureFailures` | as in one build: such a class trips nothing |

- **When a repeat counts.** A try makes good for the others of its part if it has no failed test **and**, for each class that failed in another
  finished try, ran each method of that class at least as often as that try did, skipped ones not counted. Of several such tries the one with the most finished test tasks counts, and among those the one with the most executed tests. Without one, a try with a failure counts, and the run fails.
- **A failure outside of a test cannot be made good.** Nothing shows that the repeat executed what failed. That is a failure in the setup of a class, for example.
  The run needs a new start. A build that repeats failed tests itself has a failed and a passed execution in one try, and the repeat of the part needs as many.
- **A missed failure trips the switch before the last step refuses for another reason**, such as a missing part. The try must be finished, sealed, and of this plan, and no. 1 and 2 of list C must hold. If they do not, nothing trips, the files stay, and the
  last step can run again.
- A repeat has exactly the assignment of the first try. After an unfinished try the classes may be divided anew.

**Named limits.** People or scripts copy the files:

- A failed try is hidden if its file is not copied, or is deleted, **and** no other try saw it in its directory when it started. Copy
  the complete directory of each machine. A key stops a forged file, and not a missing one.
- A build that was killed, or a test JVM that crashed, takes its failures along. That is so in one build, too.
- A run whose last step never happens trips no kill-switch, whatever its parts found.

### What is weaker than in one build

1. The evidence passes through files. The plan is made again, the results cannot be. For a release, use the key.
2. A flaky chosen test gets green more easily: one part is repeated and not the whole run, so the tests never have to pass together. The receipt says where.
3. Each part tests class files with the graph of the plan. What the graph leaves out can differ.
4. What section 5 does not compare (environment variables, `jvmArgs`, services that the tests use) can differ between the
   checkouts, and one receipt speaks for all of them.
5. Tests of different parts never meet in one JVM.

**Not covered.** Dirty working trees (a temporary commit is enough), a repeat of single classes, half a test class, parts from another operating system,
several projects in one directory, and any dispatching, copying, or repeating by the gate.

**Proof.** "Engine" is `SplitGateRunTest`, which gives the engine the files that Gradle and a test JVM would leave. "Plugin" is `RealEngineGatePartsTest` (plugin,
engine, and recorder on a small JUnit project) and `GatePartsRulesTest` (command lines). All checkouts were on one machine.

Shown:

- The same problems, missed failures, inventory, and kill-switch as `verify` on the same results, for green, failed, missing, skipped, fewer, and more
  tests, `FULL` and `SCOPED` (engine). A `SCOPED` and a `FULL` run in parts pass, and `testGateCheckReceipt` accepts the receipt (plugin).
- Refused at the start of a part: each difference of list A (engine). An uncommitted file and another commit also in the plugin. A shallow clone without the baseline is accepted (engine).
- What changes during the tests leaves `STARTED` (engine), and so do a changed state of the run, a killed test JVM, and a task that is disabled or gets another option although the part has nothing of it (plugin).
- A class in no part or in two, a task without a listed class, an unfinished try, a wrong id in `testGateUnfinished`, a missing try that another one saw, a copy, a foreign,
  a changed, and an additional file, a link to a directory, and a link to a file (this test is skipped where the user cannot create symbolic links): refused (engine).
- A test taken out of `plan.json`, other properties, another library, Java, commit, or a dirty tree in the last step, and another id of the run (engine; a forgotten property and the id also plugin).
- A repeat makes a chosen test green, and does not if it ran the test less often or if the failure was outside of a test. A missed failure trips the
  switch although the repeat passed (engine, plugin), and although the last step refuses for something else, such as a file that it cannot read (engine).
- An id that a try already has is refused, and so is one that is only reserved (engine).
- A task without a known test that ends before its tests is `TASK_NOT_EXECUTED` in a `FULL` run (engine, plugin). A task whose patterns leave out all of its selected classes needs no marker (engine).
- A kill-switch that trips while the last step or `testGateVerify` reads the working tree fails a `SCOPED` run (engine).
- An argument file that a task writes is there in a new checkout if `testGatePreparePart` depends on that task (plugin).
- A `SCOPED` part runs no other test. The configuration cache gives a second part its own tests. A disabled `testGatePreparePart`, `testGateRunPart`, `testGatePlan`, or `testGateVerifyParts` leaves no green build, and without the first one no test runs. A compiler error leaves no old receipt, also not one with a place of its own (plugin).

Open:

- Parts from different machines.
- `proveMutations` has no option for a gate run in parts, so no mutant of the catalogs was judged by one. No Spring Boot and no Grails application ran in parts.
- No test has a file system that cannot move a file in one step.

## 14. Several projects in one build (**New**, stage 1)

A gate belongs to one Gradle project. That project often depends on others of the same build, and before this section every
change there was a full run. Now the gate also covers the projects that its test tasks run code of. The plan, the
baseline, and the receipt are still those of the one project with the gate. Project-qualified class names and one gate for a
whole repository are not part of this stage.

No file format changes. The graph, the baseline, and the plan name classes and files as before, and the classes of a
covered project are production classes like the own ones. Two things are new for whoever reads them: `ignoredChanges` can
have files that no option names (rule 9), and a class path has names for what a covered project builds (below). So the first plan
against a baseline of an older version is `FULL` (`TEST_CLASSPATH_CHANGED`) if a test task uses such a project. Requests have four
optional members: `project.dependencyClassDirs` names those of `mainClassDirs` that are of other projects, and a `plan` request has
`dependencySourceDirs` (rule 8), `unrelatedSourceDirs` (rule 9), and `notFollowedDirs` (rules 2 to 4).

**Words.** *The walk* is every task of this build that a participating test task or a task of this gate depends on, directly or not, and these
test tasks. A *loose* task is any other task of this build that is scheduled, for example a finalizer or one that must only run in some order, unless it depends on all
participating test tasks and so comes after them. Nothing tells whether it runs before a test. A loose task that is switched off (`enabled = false`) and has no output in a class or resource
directory of rule 2 counts as not scheduled, unless a reader below has an input that overlaps an existing output
of the disabled task. Then it counts as a reader of everything. The tasks of the gate are neither, and those of
an included build are not followed.

For this check and the outputs of loose compilers in rule 3, every task of the walk counts as a reader. Loose tasks
count too, except the Java and Groovy compilers of source sets and the usual ends of a build in rule 2 (archives,
tests, start scripts and the tasks that find the main class). So a second application that also uses the library
can compile, package and test its classes in the same build.

An enabled task can replace a file of a disabled task if it declares the same output path and the plan and the reader
both depend on it. A shared directory is insufficient. A runtime jar of a covered project that the plan waits for
counts as replaced for every reader. For example, a library can give `jar` the same file name as its disabled `bootJar`.

- A source set of another project is **covered** if one of its tasks (`classes`, `processResources`, the jar, or a task that writes its
  classes) is a direct build dependency of the class path of a participating test task. Gradle puts the projects that a dependency
  depends on in turn on the same class path, so that is transitive. A source set whose class directories are those of
  a participating test task has tests and no production code, and is handled as before (section 10).
- A source set is **unrelated** if its project has no task in the walk, or if its project is covered and no task of the walk builds the source
  set, for example the tests of a library. In both cases the project must have no loose task.

**What selects.** The class, source, and resource directories of the covered source sets, the subdirectories of `grails-app` of a
covered project, and with the Grails adapter its compiled views go into the graph and into the recording, exactly like those
of the project itself. So sections 4 to 8 hold for a change there, with the exceptions below: a new or changed class
of a library selects by the same edges, recordings, and rules, and a resource that nothing models is
`UNMAPPED_FILE`.

The pages in `grails-app/views` of a covered Grails plugin are nodes like those of the application, with the edges and recordings of "Pages (GSP)" in section 6. If the application and a plugin have a page
of the same path, whatever renders that path is linked to both files: Grails takes the one of the application, and a new or deleted page of the application changes which one that is. A page of the
application needs a compiled class from the manifest of the application. For a page of a plugin it is the class of that path in the manifests of the covered projects whose
`SOURCE_CHECKSUM` is that of the file. Without one, the page is `UNANALYZABLE_FILE`.

**What escalates.** In addition to sections 5, 6, and 8:

1. *Everything that is neither covered nor unrelated.* It is unknown (`UNMAPPED_FILE`), as before: a project that is only
   compiled against, an annotation processor, a code generator, one that delivers only an archive of its own, an included build, and every
   file that is no source file.
2. *A covered project whose code can change more than classes.* A resource that a task or a processor makes with it looks the same to the graph,
   whatever is in it. So every change below its source directories is `UNMAPPED_FILE`, and `testGatePlan` prints a note with the project and the reason. This holds
   if the project is needed by an annotation processor of a compiler of the walk. It holds too if a task of the walk or a loose one needs the project and
   writes into the class or resource directories of a covered source set or of the project with the gate. The exceptions for such writers are the
   participating tests and an `AbstractCompile` that compiles into a class directory of the graph. The compilers of Kotlin are no `AbstractCompile`, so
   this holds for what a Kotlin project depends on. It holds for every covered project if an annotation processor path has a file in the build directory of a project or among the
   outputs of a task, and no declared dependency of the path builds it, or if the path cannot be read.
   It also holds for every covered project if a task of the walk or a loose one reads what a covered project builds, whatever it does with it and however it is connected with the tests: it has an input in the
   build directory or among the outputs of the tasks of a covered project other than its own, or in the class directories or any archive of a covered project, also its own.
   So a generator that only runs in some order before `processResources` counts, and one that a library runs from a second jar of its own.
   The exceptions are a compiler (rule 3), a participating test task, an archive task of Gradle, Spring Boot, or Grails
   that reads the classes of its own project, and, if the plan does not depend on them, an archive task or a `Test` task of these, `CreateStartScripts`, `ResolveMainClassName`, and the `FindMainClassTask` of Grails.
3. *A covered source that is read as text.* If a task of the walk or a loose one that is no compiler, or a participating test task, has an input in a source directory of
   a covered project or one that contains it, every change below the source directories of that project is `UNMAPPED_FILE`, with a note. A compiler counts too if the sources are of another project than its own.
   A compiler here and in rule 2 must write to a class directory of the graph. This includes the compilers of Grails views.
   A separate `JavaCompile` that makes a native header for a test, for example, counts like any generator.
   A complete build also runs the Java and Groovy compilers of source sets outside the graph. They keep the exemption only if they are loose
   and none of the readers above has an input that overlaps any of their outputs, including headers and generated sources.
   A compiler of a source set outside the graph that a participating test needs counts even when its classes have a digest on
   the class path, for example the compiler of `test` when only `integrationTest` participates.
   A Kotlin compiler counts as a compiler only for a class directory of the graph. So with `build testGateVerify`
   the Kotlin test compiler of a library can make every edit of that library a full run. Kotlin is unverified.
   Two Grails tasks count as compilers too. The tag library index of `GenerateTagLibraryIndexTask` is an input of the Groovy compiler and an entry of the jar.
   Only the page compiler reads the views of `GenerateScaffoldedViewsTask`. For a page class linked to a GSP file by `gsp-class`, selection goes by
   that file (section 6). The other generated classes are compared by their digests.
   If the inputs of a task cannot be determined, every covered project counts as read. A loose task counts whatever becomes of its result: at the time of the plan, a
   file tree over an output that is not written yet is empty, so nothing shows who will read it. So a coverage or style report, `javadoc`, or a jar with the sources of a library
   that runs in the same build makes every change in it a full run, unless the task depends on all participating test tasks. Leave it out of that build, or let it depend on the tests.
4. *A source directory of two projects.* If a source directory of a covered project is one of another covered project or of the project with the gate, or contains one, or is in one, every
   change below the source directories of the covered ones is `UNMAPPED_FILE`, with a note: what reads the file for one project says nothing about the other.
5. *Build logic, wherever it is.* The core rules for Gradle files, `gradle.properties`, and lock files name files in every directory, so the
   build script of a dependency and also that of an unrelated project escalates. `gradle/**`, `buildSrc/**`, and `build-logic/**` in the repository root escalate as
   before.
6. *Two different classes with one name* in the class directories of the graph fail `testGateGraph`: the graph and the recording know a class by its name
   alone. The message names both files. Two equal files are accepted, but then no source file is known for the class, so an edit of either is
   `UNMAPPED_FILE`. This also refuses a test class that replaces a class of a library under its name, which worked while
   the library was only a file on the class path.
7. *A jar of a covered project with other code than its class directories.* It is an entry with a digest, like a library, so every difference is
   `TEST_CLASSPATH_CHANGED`. The jar of the project itself still fails the run. If a recorded test runs a class that differs from its
   class file, the recording fails as before (section 7).

8. *A deleted source file of a covered project* is `UNMAPPED_FILE`, also if it was renamed or moved. A task may have read it through a pattern, and then its inputs show nothing of that.
   For the project with the gate, sections 4 to 6 decide alone, as before. If the graph of the baseline has the file and it was below no source directory of this build, nobody can tell whose it was: a source directory
   can vanish with its last file. Such a file is `UNMAPPED_FILE` as well, wherever it was. With the Grails adapter, `grails-app` of the project with the gate counts as a source directory here.

`policy.ignored` turns off rules 2, 3, 4, and 8 for the files that it names, like every other `UNMAPPED_FILE`.

**What is ignored.**

9. *A new or changed `.java` or `.groovy` file below a source directory of an unrelated source set* is no reason for a full run, unless one of these
   holds: a task of the walk or a loose one, also a compiler, has an input in that source directory or one that contains it, or its inputs cannot be determined; a task that counts in rule 2 has an input in
   what that project builds, which can only be left from another build; the directory contains the directory of a
   project or is in an included build; a core rule or an `alwaysFullRun` path matches the file; a graph models it; or it is in the source inventory of the
   baseline or of this checkout. The rules of the adapters do not apply there, because no participating test runs the code. It still selects through
   `sourceReadingTests` and through edges of kind `reads`. `ignoredChanges` lists it, and the summary says
   `  <n> changed files belong to no project that a gated test task uses: <path>, ...`.

Every other file of such a project, and every deleted file, runs everything. A deletion leaves no trace in the inputs of a task that names a directory or a pattern.
A rename is a deletion too. A loose task can run at any time, also between the tests, so it makes its project count as used:
`testGateVerify` for several projects in one build leaves out less than for one of them.

Inputs, outputs, and directories are compared as they are written and as real paths, and the links inside of an input directory are followed. So a link, a junction,
a short name, or another case leads to the same directory. If that fails, for example at a link that leads nowhere, everything counts as read and as written.

**Class paths.** The names of section 10 with the path of the project in front: `:lib/build:classes/java/main (project)` for a directory, `:lib/lib.jar (project)`
for a jar whose classes are the compiled ones, and `:lib/lib.jar!<entry> <digest>` for what else is in the jar. A file of the directories that is
not in the jar, also a class, is `:lib/lib.jar!<entry> absent`. A jar that does not exist is no entry, as for every library: a condition may skip the task that
builds it if nothing is left of it (section 10).

**When it is found out.** While Gradle puts the task graph together, the plugin finds the covered source sets, because `testGateGraph` depends on what builds their classes for the class paths, and
asks the tasks for their dependencies. It adds no `classes` task, which the build may not need and which may come after the tests. That what is on the class path of one participating test task cannot come after another one is no new limit: the plan waits for all these class paths. Later, Gradle cannot look up a dependency on a task of another project by its path any more. All the rest is decided
when the task graph is ready, with these answers and with what the graph itself says about the scheduled tasks. A project that a build script added to a class path in between is in the walk then
and not covered, so it is unknown. A task on which the plan depends tells what it reads right before it runs or is found up to date, from a
condition that is always true. So it also does if it has no source or comes from the build cache. One thing is left out: the Groovy compiler of a source set needs no Groovy if it has no source, and Gradle then
cannot tell its inputs. It reads nothing. The same holds for a loose Groovy compiler of a source set.
If another condition skips a task before the plan, that condition may have read the inputs, and a test may find out whether the task ran. Such a task counts as a reader of everything (rule 3).
A task of the walk that is switched off (`enabled = false`) reads nothing if none of its declared outputs exists. Otherwise it counts as a reader of everything as well. What is there is of an earlier build, and nobody knows which sources it was made from.
For a disabled loose task the check under "Words" applies, so a sources archive that nobody reads can stay on disk. The plan asks at last, when all of these tasks have run.

Of every other task, the inputs are stored in the configuration cache and read before the plan: those of the own project by `testGatePlan`, and those of every other project by a task there, `testGateReadInputs-<path of the project with the gate>`,
on which the plan depends. The plan cannot read them itself: an input can be a configuration that nobody has resolved yet, and in a parallel build Gradle lets only a task of the same project resolve it. If such a task does not run, the tasks that it looks at count as readers of everything. The cache cannot store an input that refers to its own task, for example a filter with a property of it: a Groovy closure is then broken, so everything counts as read, and
a Java or Kotlin lambda fails the build. So the inputs are stored only for participating test tasks and for task types of Gradle, Spring Boot, Grails, and Kotlin. A task of another type with inputs that the plan does not depend on counts as a reader of everything, too, and the
note says so. The remedies are those of rule 3, and to let the test classes depend on the task. The task actions get paths, names, and file collections, never a
project or a task, so the configuration cache keeps the result, and a change of
a build script finds it anew. With isolated projects none of this is allowed, and with configure on demand
Gradle evaluates the other projects too late for it. Then no other project is covered or unrelated, every change there is `UNMAPPED_FILE`, and
the plan says so. The same happens, with the error in the note, if Gradle does not answer one of these questions. If that is only when the task graph is ready, the classes of
the covered projects are in the graph already, and every change below their source directories is `UNMAPPED_FILE`. The gate does not fail the build for either.

**What a scoped run can miss now**, where the change was a full run before:

- a test that reads a source file of an unrelated or covered project as text, with its own code and without a declared input. `sourceReadingTests` and
  `alwaysFullRun` name such files; a declared input of the test task is enough too (rules 3 and 9);
- a task or build logic that reads such a source file without declaring it, also while the build is configured;
- a test that declares a file tree over an output of a loose compiler that does not exist yet when the plan looks.
  The tree is empty then. Name the output file or directory directly or let the plan depend on the compiler;
- a task that runs code of a covered project without having it among its declared inputs, and writes a file that a test reads, but neither to the class or resource directories nor to the class path. Also one of the tasks that
  rule 2 leaves out, for example an application archive that a test starts or that a generator of the application runs the library from.
  For code of the project itself, this is true of every task;
- a page or a view template that a task also copies as data, if a test reads that copy: the graph knows only what renders it. The same is true of a page of the project itself. `sourceReadingTests` names such a test;
- a comment in a source file that an annotation processor copies into a resource in the class directory, for example as the description of a configuration property, if a test reads that resource: the classes are the same.
  The same is true of code of the project itself. An escalation would make each comment in such a class a full run;
- a gate run in parts whose later builds schedule other tasks of an unrelated project: the plan knows only the build that made it;
- everything that sections 6 to 8 name as a limit for the code of the project (state in the JVM, reflection, other processes), now for the code of a library, too.

**Proof.** The tests are `ImpactSelectorTest`, `UnrelatedFilesTest`, `ReadDirectoriesTest`, `OtherProjectsTest`, and `TestClassPathsTest` for the rules, `DependencyProjectsTest` for the discovery with small builds, and
`RealEngineProjectsTest` with the engine and the recorder. The fixtures `spring-boot-projects` and `grails-projects` have an application, a library or a Grails plugin, and a project that nothing uses; `proveMutations` runs their catalogs. Open: Kotlin.
