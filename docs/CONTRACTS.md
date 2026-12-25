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
  other resources and at boot, where the edge would turn every changed class into `BOOT_READS_CLASSES`. A call is every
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
- `graph.json` stores `sourcesDigest`: SHA-256 over the sorted paths and content digests of all files below the source and
  resource directories. `plan` recomputes it for the head graph and exits with 3 if it differs, because the classes
  were then not compiled from these sources. An edit in the moments between compilation and `graph` is not detected.
  If files cannot be read, the command fails with the first of them by path, after every read has ended, so the
  message does not depend on timing. That is the graph of a build. The committed graph of a baseline has the digest
  of the entries `sourceFiles` of its `coverage.json` instead (**Changed**), which a key protects (section 5): the
  plain digest of all files would let somebody test a guess about a local file with few possible contents.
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
  baseline graph lists a class as a test but the baseline inventory has no report for it, the complete recording settled
  that it has nothing to run: it is neither selected nor expected by `verify`, as long as the family has the same
  members, shapes and method bodies. With only a body change it is selected but may still have no report. Both
  exceptions require that the task finds tests in the same way
  (`TEST_DISCOVERY_CHANGED` in section 8). A filter that was active
  in the recording proves nothing about a run without it. With the same filter, the class stays unexpected, because a
  complete run with that filter would not run it either. A baseline that can be read but may not narrow the run
  (section 5) takes no class out of it (**Changed**): the class is selected, and `verify` does not expect a report
  of it while its shape digest is unchanged and the task finds its tests in the same way. Else every complete run
  without the seal key failed in a project whose task leaves a class out by its tag.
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
      plugin. In a resource directory of the request it is a change with each commit, and `policy.ignored` can
      name it. Not tested with that plugin.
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
    `POLICY_PATH` explain the comparison with the baseline inventory and when `policy.ignored` can name it. Such a
    file has one reason (**Changed**: it had both): if a rule matches it, `POLICY_PATH` says what the file is and
    what to do, and `UNMAPPED_FILE` is left out. A file of the commit that matches a rule and that nothing models
    still has both.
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
    written with other bytes: name it in `policy.ignored`, which for a file that Git does not track also leaves out
    the rules of the core and of the adapters (**Changed**: a file below `META-INF` stayed `POLICY_PATH`, so this
    advice did not help for it). The time in `META-INF/build-info.properties` needs no setting ("Time of the
    build"). A checkout whose directories are spelled in another case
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
    is wrong, and `verify` compares the run with the tests of the baseline: `NEW_SKIP`, `FEWER_TESTS`, the rules for
    renamed tasks and moved tests (section 9), and `BASELINE_CHANGED` if the file is another one by then. The plan
    takes from it which tests there are (**Changed**: it took them from the head graph alone): a class of the
    baseline that still exists is selected also if the graph finds no test in it any more, unless the graph found
    its tests at the baseline and the plan names the edit that removed them (section 9, classes without a result),
    and a class in which the recording found no test needs no report (section 4).
  - *May it narrow the run?* Only if also its receipt is acceptable (`BASELINE_UNSEALED`, or `BASELINE_INVALID` for a
    receipt that is damaged or describes other files), `B` is in the clone (`BASELINE_COMMIT_UNAVAILABLE`), and the
    toolchain is the recorded one (`TOOLCHAIN_MISMATCH`). Otherwise the run is `FULL` with that reason. With a
    toolchain mismatch the sources are still compared with `B`, so the append-only check runs and `baseCommit` is set.
    With the other three reasons nothing vouches for `B` or `B` is not there: `baseCommit` is `null`, no source is
    compared, and no edit of a test is known. `verify` therefore excuses no missing test there: `FEWER_TESTS` fails
    also for a test whose source was edited. It also goes through every class of the baseline, not only those with
    a report (**Changed**): a class with results in the baseline that has no report in its task (or, for a renamed
    task, in the task that is compared with it) and is not selected there fails with `FEWER_TESTS`, which covers a
    deleted test class and a task that does not take part any more; a class that lost its only test is selected and
    fails with `TEST_NOT_EXECUTED`. Each of these messages ends with the reason of the plan and what to do: for
    `BASELINE_COMMIT_UNAVAILABLE` to fetch the history, for `BASELINE_UNSEALED` that a run which can check the seal
    decides, normally that of CI with the seal key. With a base commit the plan saw the edit, and a deleted test
    class is no problem of the verification; neither is a class that stays without a test (section 9, classes
    without a result).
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
    a tag passes without a report until it gets another test.
- A dirty recording is refused by `merge`.
- `merge` refuses a recording with a test class that a shard names and no report has. The message names the two
  possible causes (**Changed**: it named none): a result is missing, or the class started and Gradle reported nothing
  of it. A class whose only test is a `@TestFactory` without tests is no such case (**Changed**): Gradle 9.0.0 writes no
  report of it, but the test owners have the factory with every version (section 9), as one test that ran.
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
The boot set therefore stores the **methods** that were entered in a boot window. It can also contain code that
computes a result a framework keeps for later callers, for example through `@Cacheable`. The engine cannot tell
which of the two put a method in the set.

Escalate a changed class `C` when one of these holds:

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
   test support of Grails (`grails/testing/`, `grails/plugin/geb/`, `@Rollback` and `@Transactional` of GORM).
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
   tests depend on their order already in a full run, and a scoped run shows only what its tests do together.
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
all `contextTests` instead.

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
ours, because tests can replace and reorder those. `ContextLoadTransformer` brackets, by signature and not by class name:

- `loadContext(MergedContextConfiguration)ApplicationContext`. At run time only objects that implement
  `CacheAwareContextLoaderDelegate` count, since context loaders have the same signature. On entry, the delegate's own
  `isContextLoaded` says hit or miss, which does not touch the LRU order. A miss is a boot window from entry to exit, also by
  exception. It contains evictions, pauses, parent contexts (nested windows), Spring Boot runners, and failed starts.
- `restart()` and `pause()`. Spring 7.0 and 7.1 run application code during a hit only through these two, called by the context
  cache. Inside a hit they are windows; an ordinary hit has none, so background threads of a test stay out of the boot set.
  Outside of a load (pause mode `always` after a class, `@DirtiesContext`) pausing and closing belong to the running test.
- `getSingleton(String, ObjectFactory)Object` and `getObjectFromFactoryBean(FactoryBean, ...)Object` of bean factories
  (**Changed**: late creation). A cached context creates lazy singletons, for example a `@Lazy` bean behind an
  `ObjectProvider`, and the objects of singleton factory beans in the test that asks first. Later tests get them from the
  context and enter nothing that made them. Each such creation is therefore a window, if its bean
  factory belongs to a cached context: the context that a load returned has it, or it created something inside a window
  (child contexts). Unlike a boot, such a window adds to the boot set and takes nothing from the running test classes,
  because a background thread may cause it at any time; it may span test classes and the end of the plan. Creations inside
  a boot, a restart, or another creation are part of that window. A factory bean is asked `isSingleton()` like the bean
  factory does; an object that is made for every caller has no window. A context that a test makes itself has none either.
  Cost: an edit of code that creates a lazy bean, including its constructor, is a full run, as for every other bean.
  Known limit: a bean of another scope is credited to the test class that created it. That is right for scopes that end
  with a request or a step, and misses later users of a scope that outlives the test class, for example the refresh scope
  of Spring Cloud, when only the code that created the bean changes.
- The constructors of `TestContextManager`, only for the checks below.

The running test class is the context user. We never load a context, so the order of everything stays as it is without us.

`uncertain` is called if a `TestContextManager` was created and its delegate was not found, or the class that declares the
delegate's `loadContext` was not observed, if a context class has a `restart()` that was not observed, if the class that
declares one of the two creating methods of a context's bean factory was not observed, if a context booted during a load
that began as a hit, and in Spring AOT mode. "Observed" means the class of this name and this class
loader, so another delegate says nothing about the one in use. Hidden classes cannot be observed.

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
  the `jacoco` plugin.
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
- `ContextLoadTransformer` and `ContextLoads` report the boots of Spring contexts (section 6). They use reflection and names, so
  that the jar has no Spring dependency. Statistics are observed facts: contexts returned by a load, returned again for an
  equal configuration, and closed during a load.

```java
public final class TestGateRecorder {
    public static TestGateRecorder current();      // a no-op instance unless recording is enabled
    public boolean enabled();
    public void testStarted(String testClass);     // top-level class; nested calls for the same class are counted
    public void testFinished(String testClass);
    public void bootStarted(String contextId);     // ends the running segment first
    public void bootFinished(String contextId);    // the window goes to the boot set; also call it after a failed boot
    public void creationStarted(String contextId); // a window that also stays with the running test classes
    public void creationFinished(String contextId);
    public void contextBooted();                   // stats only: a real boot, not a window around a restart
    public void contextRebooted();                 // stats only: that boot was not the first of its configuration
    public void contextEvicted();                  // stats only
    public void contextUsed();                     // marks the running test class, or both neighbors of a gap
    public void uncertain(String reason);          // the recording cannot become a baseline
}
```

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
| `POLICY_PATH` | a changed path (old or new name) matches a rule; not for a rule of the core or of an adapter if `policy.ignored` names the file and Git does not track it ("Ignored files" below) |
| `UNMAPPED_FILE` | not ignored, no class of base or head comes from it, and no contributor declared it; or a `.gitattributes` file in any directory, which no option ignores (section 5) |
| `UNANALYZABLE_FILE` | a contributor or scanner gave up on it |
| `TEST_WEAKENED` | an existing test source changed in a way that is not append-only, was deleted, or was renamed |
| `BOOT_METHOD_CHANGED`, `BOOT_SHAPE_CHANGED`, `FRAMEWORK_CLASS_CHANGED`, `BOOT_VIEW_CHANGED`, `DISCOVERABLE_CLASS`, `INITIALIZER_CHANGED`, `BOOT_READS_CLASSES` | section 6 |
| `MODULE_CHANGED` | a `module-info` class was added, was deleted, or has a different digest |
| `NEW_TEST_TASK` | a test task has no inventory in the baseline |
| `TEST_TASK_MISSING` | the baseline has results of a test task that does not take part any more |
| `TEST_DISCOVERY_CHANGED` | `discovery` of a test task differs from the baseline, or a test class of both, or a class nested in one, is now left out or no longer left out |
| `TEST_CLASSPATH_CHANGED` | a file on the class path of a test task that the project does not build has another content, name, or position |
| `UNMAPPED_TEST` | the baseline has results of a test that is not a class of base or head, so nothing can select it |
| `FORCED`, `SHADOW_MODE` | requested; does not affect `naturalDecision`, and neither does `KILLSWITCH_ACTIVE` |

Changed classes are those whose digest differs between base and head, plus added and deleted ones. A changed source file
whose classes all have equal digests (comments, formatting) affects nothing but the classes that read class files
(section 4). A changed GSP file escalates as
`BOOT_VIEW_CHANGED` only if its page ran at boot, or if there is no evidence about that (section 6); its tests are selected as usual. Selected tests: backwards closure over base
edges, head edges, and `test -> class` edges from coverage, starting at the changed classes, the changed declared files, and
`route:project-classes` if a class or a source file of a class changed (section 4); plus changed and added tests; plus tests of the head graph that
are not in the baseline inventory; plus tests without recorded coverage; plus canaries. Deleted tests are not selected. A canary that does not exist is an error.
**Skipped classes (Changed).** A test class whose tests were all skipped in the baseline ran no code, so its coverage
cannot tell which change lets the tests run. It is selected whenever any file differs from the baseline (reason
`NO_COVERAGE`). If its tests are skipped again, that costs nothing. A class in which only some tests were skipped is
selected through what the others and its conditions ran; what a skipped test alone would have run is not known.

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
for a complete run because of it (a file that is the subject of an escalation after all is not among them), and the
summary names up to five of them. Tested: a generated file below `META-INF` that Git ignores is `POLICY_PATH` with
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
`naturalDecision` is `SCOPED`. If the selector itself said `FULL`, it did not miss anything.

## 9. Engine command line

`Main <command> --request <file.json>`; exit code 0 success, 2 gate failed (reasons on stderr), 3 usage or internal error,
4 configuration error. The plugin treats every code except 0 as a failure of the gate. Every request has
`"schemaVersion": 1` and, except `clear-killswitch`, `"project"`: the fields of `ProjectLayout` with string paths. Absent
optional inputs are `null`. All members are required.

| Command | Further request members | Writes |
|---|---|---|
| `graph` | `gateFiles` [paths], `output` | `graph.json` |
| `plan` | `mode` (`preflight`, `shadow`, `authoritative`), `forceFull`, `baseRef`, `headGraph`, `baseline` {`coverage`, `graph`, `receipt`, `requireSealed`}, `otherGateFiles` [paths], `toolchain` {string map}, `testTasks` {task: {`discovery` {string map}, `excluded` [classes], `classpath` ["name digest"]}}, `testClasspath` {task: [paths]} (optional, section 6 rule 3), `policy` {`alwaysFullRun` [globs], `disabledRules` [ids], `ignored` [globs], `escalateOnBootSetTouch`, `enforceAppendOnlyTestEdits`, `canaries` [classes], `sourceReadingTests` {class: [globs]}, optional `perCallCallbacks` [strings]}, `killSwitch`, `auditLog`, `output` | `selection.json`, summary on stdout |
| `merge` | `headGraph`, `gateFiles` [paths], `shards` (directory), `junitXml` {task: directory}, `testOwners` {task: file}, `recordingId`, optional recording `policy` (below), `executions` {task: file}, `testTasks` as in `plan`, `toolchain`, `outputCoverage`, `outputGraph`, `outputReceipt` | the baseline |
| `verify` | `selection`, `headGraph`, `baselineCoverage`, optional recording `policy` (below), `junitXml` {task: directory}, `testOwners` {task: file}, `executions` {task: file}, `toolchain`, `killSwitch`, `auditLog`, `otherGateFiles` [paths], `tripOnMissedFailure`, `infrastructureFailures` [classes], `output` | `receipt.json` (type `RUN`), maybe the kill-switch |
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

The engine adds the digest of the recording policy to the toolchain map that the baseline, plan and receipt
already bind. The reserved key `policy.perCallCallbacks` has the SHA-256 of the canonical JSON array of the
distinct entries in Java string order, including its final line feed. The engine omits the key for an empty
set, so older requests and recordings mean the empty set. A different set from the baseline gives
`TOOLCHAIN_MISMATCH` and a complete run. A different set at verification gives `TOOLCHAIN_CHANGED`.
The plugin sends the entries, never the reserved key. A malformed entry is a configuration error (exit 4)
that names `policy.perCallCallbacks` and the entry.

`merge` compares the execution markers with `recordingId`, so that a skipped task cannot stand for an empty one. The
setups in `testTasks` are those from before the first test task ran.

`selection.json` contains the content digest of every changed file (`null` if deleted) and the SHA-256 of `headGraph`, and a
unique `planId`. `verify` recomputes them and fails on any difference: a receipt must describe the sources that were tested.
It also needs one execution marker per `Test` task with selected tests (`"executions": {task: file}` in the request; the file
holds the `planId`), so that reports of an earlier run cannot be used. The receipt names the digest of the change set.
The plan also names the seal that it was made with, and `verify` fails with `SEAL_CHANGED` if it runs with another
key, with a key where the plan had none, or without the key of the plan (**Changed**, section 5, "Key").

**One plan, one project (Changed).** `selection.json` and the receipt have `project`: the directory of the project
relative to the repository root, with forward slashes, empty for the root directory. It comes from `project.projectDir`
and `project.repoRoot` of the request, so a build sends nothing new. The projects of one build share commit and working
tree, and only this member tells their plans and receipts apart. `verify` fails with `WRONG_PROJECT` if the plan is for
another project than its request, and `check-receipt` with `RECEIPT_PROJECT` if the receipt is.

**Files are read once (Changed).** `plan`, `verify`, and `check-receipt` read the head graph, the baseline files, and
the plan file once each, and parse and hash the same bytes. A file that something replaces while the command runs
therefore cannot give a receipt for a plan that was not verified: the receipt has the `planId` and the SHA-256 of the
plan that `verify` read, and `check-receipt` refuses it if another plan is in the file by then.

**Renamed test task (Changed).** The baseline has no results under a new task name. `verify` compares a task that the
baseline does not know with every task of the baseline that the plan does not have any more, class by class, so a
known test that is disabled or lost on the way fails with `NEW_SKIP`, `FEWER_TESTS`, or `TEST_NOT_EXECUTED` as in a
task that kept its name. A task that was added while all tasks of the baseline are still there has nothing to compare
with; the tasks of the baseline are checked as always. The plan of such a change is `FULL` in both cases
(`NEW_TEST_TASK`, `TEST_TASK_MISSING`).

**Moved tests (Changed).** A test class that moves to the source set of another test task is found by the graph in
the new task and not in the old one any more. The plan then expects it in the new task only (it expected it in both,
and a green complete run failed with `TEST_NOT_EXECUTED`). The move must not hide a skip or a missing test. For
every task of the baseline that had the class and does not have it any more, while other tasks do, `verify` looks
for what that task ran: each reported class and name must have run at least as often in the reports of the class
in all tasks together, and so must the number of its tests, else `FEWER_TESTS` names the task that lost the class.
The skips of a class in the tasks that have no results of it in the baseline are compared, together, with what it
skipped in the tasks of the baseline that have no result of it now (`NEW_SKIP`). A skip that came along with its
class, by source set or by tag, is therefore not new (**Changed**: a class with a disabled test that got the tag of
another task failed, because only a task that the graph had lost the class from was compared). The source file was deleted in one place and added in another, which is `TEST_WEAKENED` for
the old path and so a complete run. Losing a recorded class to another task is also `TEST_DISCOVERY_CHANGED`
even if only the class directories changed. A complete run needs a nonempty report for it somewhere, bound
to that plan, even when the remaining tasks previously filtered it out. This does not require a report for a
deleted class or for a class outside a scoped selection. Two tasks can share their classes and split them by tag: a class that both
still have is not moved, and each is compared with its own results. If such a class moves to the source set of one
of them, the other one has lost it, and its part must run in the task that still has the class (**Changed**: that
task was compared with its own results only, so the part of the other task ran nowhere). A class of the baseline
that the graph does not take for a test in any task stays where it was, because another test engine may run it.

**Classes without a result (Changed).** A class of the baseline that still exists was selected and had to show a
result in its task. Three everyday edits take the result away for a good reason, and a green complete run failed
with `TEST_NOT_EXECUTED`: the class is made abstract and a new subclass runs its tests, its last test is removed and
the class stays as a helper, or its tests get a tag with which another test task runs them. Now:

- *No test any more.* The plan does not select a class of the baseline in a task if the graph found a test in it
  for that task at the baseline, finds none in it in any task now, and the plan names an edit of its sources: the
  class, a nested class, a supertype, or an annotation of the project, in either graph. Named means `TEST_WEAKENED`
  for that file, or, without the append-only check, a changed file. The graph decides with the same rules both
  times, so this is not the case of a class that another test engine runs: such a class was no test for the graph
  at the baseline either, and it stays selected. Without a base commit no edit is known, the class stays selected,
  and the message says why (section 5). It also stays selected if it **left tests behind** (**Changed**: such a run
  passed): a class of its family still has an annotation that makes a test certainly (a test annotation of JUnit,
  TestNG, jqwik, or ArchUnit, or a feature method of Spock), or it inherits from a type outside of the project that
  could declare tests, and it is in the family of no test class of the head graph. An example is a class made abstract
  without a subclass. Its tests are in the sources and run nowhere, so the run fails with `TEST_NOT_EXECUTED`, and the
  message says to add a subclass, or to delete the class or its tests. This is not the case of a weakened test: that
  edit excuses a lower count of a class that ran, and never a class without any result. Known limit: if the only sign
  of a test is an annotation of a library that the engine does not know, the class counts as one without tests.
- *Tests in another task.* The graph does not evaluate tags, so a class of two tasks that share their classes stays
  a test of both. If a selected class of the baseline has no result in its task, the plan names an edit of its
  sources as above, and the class has results in other tasks of this plan, `verify` adds up what all tasks of the
  baseline ran of the class, by reported class and name, and compares it with what the other tasks ran now. If
  nothing is missing, the task needs no result and a notice says so. This holds for a class that gets the tag of
  another task and for a class whose last test of this task gets it. The sum is over all tasks, so a class that two
  tasks ran with the same names must still run twice.
- *Otherwise* `TEST_NOT_EXECUTED` says why the edit does not explain the missing result: the first name that the
  other tasks ran less often than the baseline, that no other task has a result of the class, or, for a class in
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
  "schemaVersion": 1,
  "task": ":test",
  "run": "<the id in the execution marker of this task: the planId, or the recordingId>",
  "results": [
    {
      "classes": ["p.LowerTest", "p.Base$Cases"],
      "executed": {"a()": 1, "[1] x": 2},
      "skipped": {"b()": 1},
      "failed": {"a()": 1},
      "childless": [
        {"name": "shown template", "descriptor": "check(int)", "executed": 0, "skipped": 1, "failed": 0}
      ]
    }
  ]
}
```

- *Results* are the descriptors without children: every one that is not composite, which is a test, and every composite
  one that ended without a child, which is a *childless* one, for example a disabled `@ParameterizedTest`, an aborted
  or an empty `@TestFactory`, and a `@ParameterizedClass` that is disabled or has no invocation. The file has all of
  them, whatever their outcome, apart from the test run and the test JVM (the descriptors `Gradle Test Run ...` and
  `Gradle Test Executor ...`).
- `classes` is the chain: the class names of the class descriptors from the outermost one down to the result. A class
  descriptor is one whose `getName()` is its `getClassName()`. If the class name of the result itself is not null, not
  blank, and not the last one of the chain, it is added at the end. Levels without a class, as an invocation of a
  `@ParameterizedClass`, are left out. The chain is empty if nothing in it has a class.
- One entry of `results` for each chain that has a result, sorted by `classes` as lists of Java strings (a list that is
  the beginning of another one comes first). An entry always has all five members.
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

*Request.* `merge` and `verify` have `"testOwners": {task: file}`, with the tasks of `junitXml`. The engine knows no
default path. A request without the member is a usage error (exit code 3), as for any member.

*Rules of the engine*, the same code for `merge` and `verify` (`TestOwners`):

1. **Marker, file, and reports belong together.** A task with an execution marker needs the file, and its `run` is the id
   in the marker. Whether that is the id of this run is the question of the marker, as before (`STALE_EXECUTION`). A task
   without a marker did not finish: if it has a `TEST-*.xml` file, nothing says who ran it, and it is refused.
2. **The form is exact:** the members above and no others, the numbers in the limits above, no chain twice, no childless
   row twice, `schemaVersion` 1, the `task` under which the request names the file. Sums that an `int` cannot hold are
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
   part of the name before the first `$`. A childless composite counts as its numbers say, with its display name and
   under the last class of the chain, whether the reports have it or not. A **class** without any test counts as one
   skipped test of itself with its display name for each time: Gradle reports it as a success also if it was
   disabled or its `@BeforeAll` gave up. A failure that a report has for a suite and not for a test case counts for every
   test class with a result under that name, or for the top-level class of the name if there is none.
5. **Anything else fails closed.** `merge` refuses the recording. `verify` ends with exit code 2, one line
   `TEST_OWNERS: <sentence>` for each problem, and no receipt. The sentence names the task and the file, for rule 3
   the reported class, the name, and both numbers, and the remedy: run the build again, so that the task writes
   reports and file together, and keep other tasks from writing `TEST-*.xml` files into the report directory. If the
   reports have a merged retry (`flakyFailure`, `rerunFailure`, and the same with `Error`), the sentence says to turn
   `reports.junitXml.mergeReruns` off, which writes several results as one test case. A result with an empty chain is
   refused with a sentence of its own: a gate that selects test classes can neither select nor miss it.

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
  The file cannot tell the retry of a flaky test from a second test with the same name, for example the invocation
  `[1] x` of another method, of which one is broken. So no number of attempts stands for a missing test either.
  With a retry plugin a flaky test therefore still fails the gate, and the run has to be repeated.

*The recorder names the same class.* A shard names the test class that ran: the outermost class of the chain. `merge`
compares the two: a class that ran a test and is in no shard of its task, and a class that a shard names and that has
no result, refuse the recording. The message for the first one names the other classes whose tests it
ran, if there are any. For a JUnit 4 suite (`@RunWith(Suite.class)`, `Enclosed`) the recorder names the suite. For a suite of the JUnit Platform (`@Suite`) it has to name the suite as well
(**Changed**; it named the listed classes, "a suite class only lists test classes"). The reasons: a member class of a
suite normally runs on its own too. If the results of both runs count for the member, every run that selects only
the member has half of the results that the baseline has, and fails with `FEWER_TESTS`; a suite that is selected
because its source changed never has a result, and fails with `TEST_NOT_EXECUTED`; and a suite that runs its members
with other options of the platform is credited to a class that ran without them. With the suite as the test class,
nothing about it is special: it is selected for everything that it ran in the recording, the classes of its members
included, and it has its own results to show.

After rule 4 every test class has exactly the results that it ran, in `coverage.json` and in a receipt. The format of
both is unchanged: the inventory entry of `p.LowerTest` has the counts of `p.Base$Cases` that `p.LowerTest` ran, and that
of `p.OldSuite` those of `p.OldTest` that the suite ran. All rules of this section then hold for an inherited nested class
and for a member of a suite as for a test that the class declares itself, without an exception:

- A class is executed if it has a result, and that can be a result of an inherited nested class alone.
- A new class, a deleted class, a renamed class, a class that moves to another task by its source set or by a tag,
  and a class that no task runs after a typing error in its tag are found by the rules above (`TEST_NOT_EXECUTED`,
  `FEWER_TESTS`, `NEW_SKIP`, moved tests, classes without a result), each for the class that it happened to. The
  message adds the class that ran if the reported class does not say it: `p.Base$Cases (run by p.LowerTest)`.
- The plan selects a test class for the reasons that every class has. It does not select the other classes that inherit
  the same nested class with it any more (`SHARED_RESULTS` is gone, **Changed**).
- An edit of the base class that can take tests away (`TEST_WEAKENED` for its source, or a changed file without the
  append-only check) excuses a lower count of every class that inherits from it, as it does for a test that the base
  class declares for its subclasses. It does not excuse a class without any result, and no additional skip.
- A base class in a library needs nothing special: the chain names the test class of the project that ran its nested
  class.
- A `@ParameterizedClass` that is disabled or has no invocation does not disturb a recording. If it ran tests in the
  baseline, its additional skip is `NEW_SKIP`, as for every other disabled test.

A baseline that an engine between the commits `ac43475` and `8551354` of this repository recorded for a project with an
inherited nested class has the results of all classes in the entry of each of them. No release contains such an
engine. A run against such a baseline fails with `FEWER_TESTS`; record the baseline again.

*Seen*, not promised by Gradle: the chains and both forms of the reports, in probe builds with Gradle 9.0.0, 9.4.1, and
9.9.4 and JUnit 6.0.3 (two levels of inherited nested classes, both kinds of suites, a suite in a suite, `Enclosed`,
disabled, aborted, empty, and failing factories, templates, and parameterized classes, failing and aborting
`@BeforeAll` and `@AfterAll`). A version that writes something else is refused by rule 3 where it matters. Known limits,
all of them refused and not passed: with Gradle 9.0.0, a factory that aborts after its first tests, because this
version writes a test case for it although it has children; tests of an engine without classes in a `@Suite`, with
Gradle 9.4.1, which reports them under the suite and not under the name that their descriptor has; and with Gradle 9.4
and later, descriptors with the same names on the whole path, which are one node there.

Tested with the engine: the form and each way to break it; both forms of the reports; every change above with real runs
of the JUnit Platform, for inherited nested classes and for classes with tests of their own; every combination of one
to three classes, one or two tests, one or two tasks, and eight changes, where the complete run passes and the missing
run of any one known class is named; every small case of a model against an independent rule; both kinds of suites with
their engines, beside their member classes; childless composites; and attempts of a retry in a recording and in a
gate run. The harness makes the file from the events of the JUnit Platform. That Gradle and the plugin write the
same is for the tests of the plugin to show.

**Skipped tests (Changed).** `verify` fails with `NEW_SKIP` if a reported class and test name was skipped more often than
in the baseline, in every mode. One case is accepted with a notice (`Note:` on stdout) instead: the baseline has this
class and name for this test class in no test task, neither run nor skipped, **and** no test of the baseline is missing in this run. A test
is missing if its class is no test class of the head graph any more, if its class has no report in its task although it
was selected there or ran in another task, or if one of its names ran less often than in the baseline. This check does
not ask whether an edit explains the loss, unlike `FEWER_TESTS`: a test that is renamed and disabled, moved to another
class or task, replaced by another class, or whose parameterized name changes still fails, because the old name is
missing in the same run. A change that removes a test and adds a skipped one therefore fails too. A new disabled
test, a new class of disabled tests, and a new skipped invocation next to the unchanged old ones pass. Once a baseline
has recorded the skip, the name is known and compared as before.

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

**No result of an earlier run (Changed).** `graph`, `plan`, and `verify` delete the file named by `output` as the
first thing after the request was read as JSON, before the schema version or any other member is looked at. So a
request with a wrong or missing member, and every later failure, leaves no graph, selection, or receipt of an earlier
run behind. Only what can be such a result is deleted: a regular file at an absolute path (a relative path, a
directory, and a link are left alone; the command then fails where it checks or writes the member). If any other
string of the request, at any depth, is the same path, the command deletes nothing and fails with exit code 3: it
would read what it has just deleted, or overwrite one of its inputs. If the old file cannot be deleted (on Windows a
file that another program holds open), the command fails with exit code 3 and names it. A request that is no JSON
object, or has no usable `output`, names no file to delete. `merge` is the exception on purpose: it keeps the old
baseline until the new one is complete.

**Modes.** `preflight` and `authoritative` are the same to the engine: both select, escalate, and verify in the same way.
The mode is only written to `selection.json` and to the receipt, so that whoever accepts a receipt as evidence can
require `authoritative`. The engine itself rejects nothing because of `preflight`. Only `shadow` changes the plan: it adds
`SHADOW_MODE`, which runs everything, and `verify` then compares the failures with `wouldSelect`.

**Summary of `plan`.** One line `SCOPED: <n> of <m> test classes (<p>%)`, or `FULL: <CODE>: <sentence>` for the first
escalation, `  also: <CODE>: <sentence>` for up to four more, the number of the others, and what the selector alone would have
chosen if only `FORCED`, `SHADOW_MODE`, or `KILLSWITCH_ACTIVE` made the run full. After that, in both cases, one line
`  policy.ignored leaves out <n> changed files: <path>, ...` with up to five of `ignoredChanges` and the number of the
others, if there are any (**Changed**: new). The codes are those of section 8. The
share is rounded to the nearest tenth of a percent, but is never `0.0%` for a selection and never `100.0%` for less than
everything.

## 10. Gradle behavior

- Activation: `testGateVerify` in the task graph turns the gate on for all participating `Test` tasks; a plain `test` run is
  unaffected. `-PtestGateCollect=true` turns recording on. Both decisions happen at configuration time.
- While active, `Test` tasks run after `testGatePlan` (`testGateVerify` depends on both), read `selection.json` in a `doFirst`, are skipped if nothing is selected
  for them, write their test owners and then their execution marker in a `doLast`, do not fail the build on their own (`testGateVerify` does), and are never up to date or from the cache.
- `testGatePlan` and the start of a recording delete shards, markers, test owners, and `TEST-*.xml` of all participating tasks, also of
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
- Test owners (section 9): while the gate or a recording is active, a `TestListener` on every participating `Test` task
  notes every result with its chain, and the task writes the file from that in the `doLast` that writes the marker,
  before the marker and with the same id, also without a result and after a failed test. A childless composite ends
  with `afterSuite` and has no `afterTest`, so the listener has to follow both. A task that writes no marker, because
  its setup differed, writes no file either. The file is next to the markers, one for each task, and is an output of
  the task as its reports are. Such a task is never up to date or from the cache (above), so nothing restores an old
  file; if something did, its `run` is not the id in the marker and the engine refuses it. A plain `test` run has no
  listener and writes nothing.
- `reports.junitXml.mergeReruns` is off for a participating task while the gate or a recording is active: it writes all
  attempts of a retried test as one test case, which does not agree with the results (section 9).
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
