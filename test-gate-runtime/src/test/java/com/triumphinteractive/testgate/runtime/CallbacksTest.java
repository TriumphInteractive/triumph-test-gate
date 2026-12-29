package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.triumphinteractive.testgate.core.json.CanonicalJson;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.junit.jupiter.api.extension.support.TypeBasedParameterResolver;
import org.junit.jupiter.api.function.ThrowingSupplier;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.AnnotationVisitor;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** The classes of these tests are the project; JUnit and ASM are its libraries. */
class CallbacksTest {

    private static final String SUPPORTS = "supportsParameter(Lorg/junit/jupiter/api/extension/ParameterContext;"
            + "Lorg/junit/jupiter/api/extension/ExtensionContext;)Z";
    private static final String RESOLVE = "resolveParameter(Lorg/junit/jupiter/api/extension/ParameterContext;"
            + "Lorg/junit/jupiter/api/extension/ExtensionContext;)Ljava/lang/Object;";

    static class Typed extends TypeBasedParameterResolver<String> {

        @Override
        public String resolveParameter(ParameterContext parameter, ExtensionContext extension) {
            return "typed";
        }
    }

    static class Resolver implements ParameterResolver {

        @Override
        public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
            return own();
        }

        @Override
        public Object resolveParameter(ParameterContext parameter, ExtensionContext extension) {
            return helper();
        }

        boolean own() {
            return true;
        }

        private Object helper() {
            return this;
        }

        static Object shared() {
            return null;
        }
    }

    /** The compiler adds the method that overrides the one of the library: it returns an object and calls this one. */
    static class Text implements ThrowingSupplier<String> {

        @Override
        public String get() {
            return "text";
        }
    }

    static class OfTheJdk implements Supplier<String>, Comparator<String> {

        @Override
        public String get() {
            return "text";
        }

        @Override
        public int compare(String left, String right) {
            return 0;
        }

        @Override
        public String toString() {
            return "text";
        }
    }

    interface OfTheProject {

        String name();
    }

    static class Named implements OfTheProject {

        @Override
        public String name() {
            return "name";
        }
    }

    /** A class of the project between the callback and the library. */
    abstract static class Base implements ParameterResolver {

        @Override
        public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
            return false;
        }
    }

    static class Derived extends Base {

        @Override
        public Object resolveParameter(ParameterContext parameter, ExtensionContext extension) {
            return null;
        }

        @Override
        public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
            return true;
        }
    }

    /** Knows nothing of a library. */
    static class Lookup {

        public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
            return true;
        }

        public Object resolveParameter(ParameterContext parameter, ExtensionContext extension) {
            return null;
        }

        public String other() {
            return "other";
        }
    }

    /** Gives the methods of its superclass to the library, and has none of its own. */
    static class Loader extends Lookup implements ParameterResolver {
    }

    /** A class of a library: only what returns a value can be kept. */
    static class Visitor extends ClassVisitor {

        Visitor() {
            super(Opcodes.ASM9);
        }

        @Override
        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                String[] exceptions) {
            return null;
        }

        @Override
        public void visitEnd() {
        }
    }

    @Test
    void aMethodThatOverridesOneOfALibraryAndReturnsAValueIsACallback() throws Exception {
        assertEquals(Set.of(SUPPORTS, RESOLVE), callbacks(Resolver.class));
        assertEquals(Set.of("get()Ljava/lang/Object;"), callbacks(Text.class));
        assertEquals(Set.of("visitMethod(ILjava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;)"
                + "Lorg/objectweb/asm/MethodVisitor;"), callbacks(Visitor.class));
    }

    @Test
    void aTypeOfTheJdkOrOfTheProjectDeclaresNoCallback() throws Exception {
        assertEquals(Set.of(), callbacks(OfTheJdk.class));
        assertEquals(Set.of(), callbacks(Named.class));
        assertEquals(Set.of(), callbacks(CallbacksTest.class));
    }

    @Test
    void aClassOfTheProjectInBetweenChangesNothing() throws Exception {
        assertEquals(Set.of(SUPPORTS), callbacks(Base.class));
        assertEquals(Set.of(SUPPORTS, RESOLVE), callbacks(Derived.class));
    }

    /** The class with the code is loaded first, and nothing in it names the library. */
    @Test
    void aMethodThatASubclassGivesToALibraryIsACallback() throws Exception {
        assertEquals(Set.of(SUPPORTS, RESOLVE), callbacks(Lookup.class));
        assertEquals(Set.of(), callbacks(Loader.class));
    }

    /** Such a class may be a subclass that gives the methods of any class to a library. */
    @Test
    void aClassFileOfTheProjectThatCannotBeReadIsReported(@TempDir Path directory) throws Exception {
        Files.write(directory.resolve("Broken.class"), new byte[] {1, 2, 3});
        List<String> problems = new ArrayList<>();
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "a/Sub", null, "java/lang/Object", null);
        declare(writer, Opcodes.ACC_PUBLIC, "value", "()Ljava/lang/Object;");

        new Callbacks(new ProjectClasses(List.of(directory)), List.of(), problems::add).of(writer.toByteArray(),
                getClass().getClassLoader());

        assertEquals(1, problems.size(), problems.toString());
        assertTrue(problems.getFirst().contains("Broken.class"), problems.toString());
    }

    /**
     * The test JVMs of a task start with the same class files. One of them reads them, and the others read what it
     * wrote. The content that nobody notices here shows that they do not open a class file.
     */
    @Test
    void theTestJvmsOfATaskReadTheClassFilesOnce(@TempDir Path directory) throws Exception {
        Path list = projectWithLoader(directory);
        assertEquals(Set.of(SUPPORTS, RESOLVE), sharedCallbacks(list, List.of()));

        overwriteUnnoticed(directory.resolve("classes/a/Loader.class"));
        assertEquals(Set.of(SUPPORTS, RESOLVE), sharedCallbacks(list, List.of()));
    }

    /** Another size or time of a class file, another class file, or a list that was written anew: all are read again. */
    @Test
    void whatAnotherStateOfTheProjectLeftIsNotUsed(@TempDir Path directory) throws Exception {
        Path list = projectWithLoader(directory);
        Path loader = directory.resolve("classes/a/Loader.class");
        sharedCallbacks(list, List.of());

        FileTime time = Files.getLastModifiedTime(loader);
        Files.setLastModifiedTime(loader, FileTime.fromMillis(time.toMillis() + 2_000));
        overwriteUnnoticed(loader);
        assertEquals(Set.of(), sharedCallbacks(list, List.of("Loader.class")));

        Files.write(loader, subclass("a/Loader", "java/lang/Object"));
        assertEquals(Set.of(), sharedCallbacks(list, List.of()));
        Files.write(directory.resolve("classes/a/Other.class"), subclass("a/Other", "a/Lookup",
                Type.getInternalName(ParameterResolver.class)));
        assertEquals(Set.of(SUPPORTS, RESOLVE), sharedCallbacks(list, List.of()));

        overwriteUnnoticed(directory.resolve("classes/a/Other.class"));
        Files.setLastModifiedTime(list, FileTime.fromMillis(Files.getLastModifiedTime(list).toMillis() + 2_000));
        assertEquals(Set.of(), sharedCallbacks(list, List.of("Other.class")));
    }

    /** The file is only a shortcut: with damage, or where it cannot be written or locked, a JVM reads the classes. */
    @Test
    void aSharedFileThatCannotBeUsedChangesNothing(@TempDir Path directory) throws Exception {
        Path list = projectWithLoader(directory);
        sharedCallbacks(list, List.of());
        Path shared = directory.resolve("classes.txt.supertypes");
        byte[] good = Files.readAllBytes(shared);

        for (int length : new int[] {0, 10, good.length - 1}) {
            Files.write(shared, Arrays.copyOf(good, length));
            assertEquals(Set.of(SUPPORTS, RESOLVE), sharedCallbacks(list, List.of()));
        }
        byte[] damaged = good.clone();
        damaged[good.length / 2] ^= 1;
        Files.write(shared, damaged);
        assertEquals(Set.of(SUPPORTS, RESOLVE), sharedCallbacks(list, List.of()));
        assertArrayEquals(good, Files.readAllBytes(shared));

        Files.delete(shared);
        Path lock = directory.resolve("classes.txt.supertypes.lock");
        try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.WRITE)) {
            channel.lock();
            assertEquals(Set.of(SUPPORTS, RESOLVE), sharedCallbacks(list, List.of()));
        }
        Files.delete(lock);
        Files.createDirectory(lock);
        assertEquals(Set.of(SUPPORTS, RESOLVE), sharedCallbacks(list, List.of()));
        assertFalse(Files.exists(shared));
    }

    /** On Windows, a file that another JVM reads cannot be replaced. Here a directory with content is in the way. */
    @Test
    void aSharedFileThatCannotBeReplacedLeavesNoOtherFile(@TempDir Path directory) throws Exception {
        Path list = projectWithLoader(directory);
        Files.createDirectories(directory.resolve("classes.txt.supertypes/content"));

        assertEquals(Set.of(SUPPORTS, RESOLVE), sharedCallbacks(list, List.of()));
        assertFalse(Files.exists(directory.resolve("classes.txt.supertypes.tmp")));
    }

    /** The recording of each JVM says it, so none of them gets the rest from another one. */
    @Test
    void aClassFileThatCannotBeReadIsReportedByEachJvm(@TempDir Path directory) throws Exception {
        Path list = projectWithLoader(directory);
        Files.write(directory.resolve("classes/a/Broken.class"), new byte[] {1, 2, 3});

        assertEquals(Set.of(SUPPORTS, RESOLVE), sharedCallbacks(list, List.of("Broken.class")));
        assertEquals(Set.of(SUPPORTS, RESOLVE), sharedCallbacks(list, List.of("Broken.class")));
    }

    /** The class {@code Lookup} of this test under another name, and a subclass that gives its methods to the library. */
    private static Path projectWithLoader(Path directory) throws Exception {
        Path classes = Files.createDirectories(directory.resolve("classes/a"));
        Files.write(classes.resolve("Lookup.class"), lookup());
        Files.write(classes.resolve("Loader.class"), subclass("a/Loader", "a/Lookup",
                Type.getInternalName(ParameterResolver.class)));
        return Files.writeString(directory.resolve("classes.txt"), directory.resolve("classes") + "\n");
    }

    private static byte[] lookup() {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "a/Lookup", null, "java/lang/Object", null);
        for (String method : List.of(SUPPORTS, RESOLVE)) {
            declare(writer, Opcodes.ACC_PUBLIC, method.substring(0, method.indexOf('(')),
                    method.substring(method.indexOf('(')));
        }
        return writer.toByteArray();
    }

    private static byte[] subclass(String name, String superName, String... interfaces) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, superName, interfaces);
        return writer.toByteArray();
    }

    /** With the size and the time that the file had. */
    private static void overwriteUnnoticed(Path file) throws Exception {
        FileTime time = Files.getLastModifiedTime(file);
        Files.write(file, new byte[(int) Files.size(file)]);
        Files.setLastModifiedTime(file, time);
    }

    /** As a new JVM finds them. */
    private Set<String> sharedCallbacks(Path list, List<String> unreadable) throws Exception {
        List<String> problems = new ArrayList<>();
        Set<String> result = new Callbacks(ProjectClasses.read(list), List.of(), problems::add).of(lookup(),
                getClass().getClassLoader());
        assertEquals(unreadable.size(), problems.size(), problems.toString());
        for (int i = 0; i < unreadable.size(); i++) {
            assertTrue(problems.get(i).contains(unreadable.get(i)), problems.toString());
        }
        return result;
    }

    /** It may declare anything, so every method that could be a callback is one. */
    @Test
    void aSupertypeThatCannotBeReadMakesEveryMethodACallback() throws Exception {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "a/Sub", null, "a/Missing", null);
        declare(writer, Opcodes.ACC_PUBLIC, "value", "()Ljava/lang/Object;");
        declare(writer, Opcodes.ACC_PUBLIC, "nothing", "()V");
        declare(writer, Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "shared", "()Ljava/lang/Object;");
        declare(writer, Opcodes.ACC_PRIVATE, "own", "()Ljava/lang/Object;");
        declare(writer, Opcodes.ACC_PUBLIC, "<init>", "()V");

        assertEquals(Set.of("value()Ljava/lang/Object;"), new Callbacks(project()).of(writer.toByteArray(),
                getClass().getClassLoader()));
    }

    @Test
    void contractsThatALibraryAsksEachTimeAreNoCallbacks() throws Exception {
        Callbacks callbacks = new Callbacks(project());
        assertTrue(callbacks.isEachTime("org/springframework/core/convert/converter/Converter", "convert"));
        assertFalse(callbacks.isEachTime("org/springframework/core/convert/converter/ConditionalConverter", "matches"));
        assertTrue(callbacks.isEachTime("groovy/lang/GroovyObject", "getMetaClass"));
        assertTrue(callbacks.isEachTime("a/Any", "$getStaticMetaClass"));
        assertFalse(callbacks.isEachTime("org/springframework/beans/factory/FactoryBean", "getObjectType"));
        // Verified reactive per-exchange contracts, without kept configuration or capability checks.
        assertTrue(callbacks.isEachTime("org/springframework/web/reactive/result/method/HandlerMethodArgumentResolver",
                "resolveArgument"));
        assertFalse(callbacks.isEachTime("org/springframework/web/reactive/result/method/HandlerMethodArgumentResolver",
                "supportsParameter"));
        assertTrue(callbacks.isEachTime(
                "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler",
                "handleExceptionInternal"));
        assertFalse(callbacks.isEachTime(
                "org/springframework/web/reactive/result/method/annotation/ResponseEntityExceptionHandler",
                "getMessageSource"));
        assertTrue(callbacks.isEachTime("org/springframework/core/codec/Decoder", "decode"));
        assertTrue(callbacks.isEachTime("org/springframework/core/codec/Decoder", "decodeToMono"));
        assertFalse(callbacks.isEachTime("org/springframework/core/codec/Decoder", "getDecodableMimeTypes"));
        assertFalse(callbacks.isEachTime("org/springframework/core/codec/Decoder", "canDecode"));
        assertTrue(callbacks.isEachTime("org/springframework/core/codec/Encoder", "encode"));
        // An RSocket requester asks it once for a connection, for the data of its setup frame.
        assertFalse(callbacks.isEachTime("org/springframework/core/codec/Encoder", "encodeValue"));
        assertFalse(callbacks.isEachTime("org/springframework/core/codec/Encoder", "getEncodableMimeTypes"));
        assertFalse(callbacks.isEachTime("org/springframework/core/codec/Encoder", "canEncode"));
        assertTrue(callbacks.isEachTime("org/springframework/http/codec/HttpMessageReader", "readMono"));
        assertFalse(callbacks.isEachTime("org/springframework/http/codec/HttpMessageReader", "canRead"));
        assertTrue(callbacks.isEachTime("org/springframework/http/codec/HttpMessageWriter", "write"));
        assertFalse(callbacks.isEachTime("org/springframework/http/codec/HttpMessageWriter", "canWrite"));
        assertTrue(callbacks.isEachTime("org/springframework/web/reactive/socket/WebSocketHandler", "handle"));
        assertFalse(callbacks.isEachTime("org/springframework/web/reactive/socket/WebSocketHandler", "getSubProtocols"));
        assertTrue(callbacks.isEachTime("org/springframework/transaction/reactive/TransactionCallback", "doInTransaction"));
        assertFalse(callbacks.isEachTime("org/springframework/boot/health/contributor/ReactiveHealthIndicator", "health"));
        // The reactive contracts of an authentication are asked for each one. The servlet contract can have a cache
        // of users before it.
        assertTrue(callbacks.isEachTime("org/springframework/security/core/userdetails/ReactiveUserDetailsService",
                "findByUsername"));
        assertTrue(callbacks.isEachTime("org/springframework/security/authentication/ReactiveAuthenticationManager",
                "authenticate"));
        assertTrue(callbacks.isEachTime(
                "org/springframework/security/web/server/context/ServerSecurityContextRepository", "load"));
        assertTrue(callbacks.isEachTime(
                "org/springframework/security/web/server/context/ServerSecurityContextRepository", "save"));
        assertFalse(callbacks.isEachTime("org/springframework/security/core/userdetails/UserDetailsService",
                "loadUserByUsername"));
        assertFalse(callbacks.isEachTime("org/springframework/security/core/userdetails/ReactiveUserDetailsPasswordService",
                "updatePassword"));
    }

    /** A project names the contracts of its libraries that are asked each time, as the policy has them. */
    @Test
    void aProjectAddsContractsThatAreAskedEachTime() throws Exception {
        List<String> problems = new ArrayList<>();
        List<String> entries = Callbacks.entries("org.junit.jupiter.api.extension.ParameterResolver.supportsParameter,"
                + "a.b.Outer$Inner.*,nodot,a.b.Type.,a/b/Type.method,a.b.Type.two words, a.b.Type.blank,,",
                problems::add);

        assertEquals(List.of("org/junit/jupiter/api/extension/ParameterResolver#supportsParameter", "a/b/Outer$Inner#*"),
                entries);
        assertEquals(List.of("nodot", "a.b.Type.", "a/b/Type.method", "a.b.Type.two words", " a.b.Type.blank", "", ""),
                problems.stream().map(problem -> problem.substring(problem.indexOf('\'') + 1,
                        problem.lastIndexOf('\''))).toList());
        problems.clear();
        assertEquals(List.of(), Callbacks.entries(null, problems::add));
        assertEquals(List.of(), problems);
        try (InputStream in = Resolver.class.getResourceAsStream("CallbacksTest$Resolver.class")) {
            assertEquals(Set.of(RESOLVE), new Callbacks(project(), entries, problems::add).of(in.readAllBytes(),
                    getClass().getClassLoader()));
        }
    }

    /** Only the list of the recorder may speak for all types. */
    @Test
    void anEntryOfAProjectNamesOneType() {
        for (String entry : List.of("*.load", "a.*.load", "a.b*.load", "*.*", ".load", "a..B.load", "a.b.Type#load",
                "a.2b.Type.load")) {
            List<String> problems = new ArrayList<>();

            assertEquals(List.of(), Callbacks.entries(entry, problems::add), entry);
            assertEquals(1, problems.size(), entry);
            assertTrue(problems.getFirst().contains("'" + entry + "'"), problems.toString());
        }
    }

    /**
     * The engine and the Gradle plugin check the same entries. docs/callback-cases.json is the one table that all
     * three are tested against, so that the recorder takes no entry that they refuse and refuses none that they take.
     */
    @Test
    void entriesFollowTheSharedTableOfCases() throws Exception {
        Map<String, Object> cases = CanonicalJson.readFile(Path.of("../docs/callback-cases.json"));
        List<String> accepted = CanonicalJson.strings(cases.get("accepted"), "accepted");
        List<String> rejected = CanonicalJson.strings(cases.get("rejected"), "rejected");
        assertFalse(accepted.isEmpty() || rejected.isEmpty());

        for (String entry : accepted) {
            List<String> problems = new ArrayList<>();
            int dot = entry.lastIndexOf('.');
            assertEquals(List.of(entry.substring(0, dot).replace('.', '/') + "#" + entry.substring(dot + 1)),
                    Callbacks.entries(entry, problems::add), "'" + entry + "'");
            assertEquals(List.of(), problems, "'" + entry + "'");
        }
        for (String entry : rejected) {
            assertFalse(Callbacks.isEntry(entry), "'" + entry + "'");
            List<String> problems = new ArrayList<>();
            List<String> read = Callbacks.entries("a.b.Type.method," + entry, problems::add);
            // An entry with a comma is two entries here. The plugin refuses it before it joins the list.
            assertFalse(problems.isEmpty() && !entry.contains(","), "'" + entry + "'");
            assertEquals("a/b/Type#method", read.get(0), "'" + entry + "'");
        }
    }

    /**
     * A class of the library that declares the method of such a contract again is asked through the contract too. The
     * same method under another contract of the library stays a callback.
     */
    @Test
    void aContractThatIsAskedEachTimeStaysOneBelowAClassOfTheLibrary() throws Exception {
        List<String> entries = Callbacks.entries("org.junit.jupiter.api.extension.ParameterResolver.resolveParameter",
                problem -> { });
        try (InputStream in = Typed.class.getResourceAsStream("CallbacksTest$Typed.class")) {
            byte[] classFile = in.readAllBytes();
            assertEquals(Set.of(RESOLVE), new Callbacks(project()).of(classFile, getClass().getClassLoader()));
            assertEquals(Set.of(), new Callbacks(project(), entries, problem -> { }).of(classFile,
                    getClass().getClassLoader()));
        }
        Map<String, byte[]> library = Map.of(
                "lib/Asked.class", type("lib/Asked", "answer"),
                "lib/Kept.class", type("lib/Kept", "answer"),
                "lib/Base.class", answering("lib/Base", "java/lang/Object", "lib/Asked"));
        ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public InputStream getResourceAsStream(String name) {
                byte[] bytes = library.get(name);
                return bytes == null ? super.getResourceAsStream(name) : new ByteArrayInputStream(bytes);
            }
        };
        Callbacks callbacks = new Callbacks(project(), Callbacks.entries("lib.Asked.answer", problem -> { }),
                problem -> { });

        assertEquals(Set.of(), callbacks.of(answering("app/Below", "lib/Base"), loader));
        assertEquals(Set.of("answer()Ljava/lang/Object;"), callbacks.of(answering("app/Both", "lib/Base", "lib/Kept"),
                loader));
    }

    /** A caller that holds the object by the type above may keep the result, also if that type is one of the JDK. */
    @Test
    void anEntryNeedsTheTopmostTypeThatDeclaresTheMethod() throws Exception {
        String connection = "getConnection()Ljava/sql/Connection;";
        Map<String, byte[]> library = Map.of("lib/Delegating.class",
                connecting("lib/Delegating", "java/lang/Object", "javax/sql/DataSource"));
        ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public InputStream getResourceAsStream(String name) {
                byte[] bytes = library.get(name);
                return bytes == null ? super.getResourceAsStream(name) : new ByteArrayInputStream(bytes);
            }
        };
        byte[] source = connecting("app/Source", "lib/Delegating");

        assertEquals(Set.of(connection), new Callbacks(project(),
                Callbacks.entries("lib.Delegating.getConnection", problem -> { }), problem -> { }).of(source, loader));
        assertEquals(Set.of(), new Callbacks(project(),
                Callbacks.entries("javax.sql.DataSource.getConnection", problem -> { }), problem -> { })
                .of(source, loader));
    }

    private static byte[] connecting(String name, String superName, String... interfaces) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, superName, interfaces);
        declare(writer, Opcodes.ACC_PUBLIC, "getConnection", "()Ljava/sql/Connection;");
        return writer.toByteArray();
    }

    /** A class with the method {@code answer}. */
    private static byte[] answering(String name, String superName, String... interfaces) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, name, null, superName, interfaces);
        declare(writer, Opcodes.ACC_PUBLIC, "answer", "()Ljava/lang/Object;");
        return writer.toByteArray();
    }

    /** Groovy writes the accessors of the fields of a trait into each class that has the trait. */
    @Test
    void anAccessorOfAFieldOfATraitIsNoCallback() throws Exception {
        String accessor = "lib_Named__name$get";
        Map<String, byte[]> library = Map.of(
                "lib/Named$Trait$FieldHelper.class", type("lib/Named$Trait$FieldHelper", accessor),
                "lib/Named.class", type("lib/Named", "name"));
        ClassLoader loader = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public InputStream getResourceAsStream(String name) {
                byte[] bytes = library.get(name);
                return bytes == null ? super.getResourceAsStream(name) : new ByteArrayInputStream(bytes);
            }
        };
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "a/Sub", null, "java/lang/Object",
                new String[] {"lib/Named", "lib/Named$Trait$FieldHelper"});
        declare(writer, Opcodes.ACC_PUBLIC, accessor, "()Ljava/lang/Object;");
        declare(writer, Opcodes.ACC_PUBLIC, "name", "()Ljava/lang/Object;");

        assertEquals(Set.of("name()Ljava/lang/Object;"), new Callbacks(project()).of(writer.toByteArray(), loader));
    }

    /** Two loaders that call themselves equal have different classes of the same name. */
    @Test
    void loadersAreToldApartByIdentity() throws Exception {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "a/Sub", null, "java/lang/Object", new String[] {"lib/Named"});
        declare(writer, Opcodes.ACC_PUBLIC, "name", "()Ljava/lang/Object;");
        declare(writer, Opcodes.ACC_PUBLIC, "title", "()Ljava/lang/Object;");
        Callbacks callbacks = new Callbacks(project());

        assertEquals(Set.of("name()Ljava/lang/Object;"), callbacks.of(writer.toByteArray(), new Same("name")));
        assertEquals(Set.of("title()Ljava/lang/Object;"), callbacks.of(writer.toByteArray(), new Same("title")));
    }

    private final class Same extends ClassLoader {

        private final byte[] named;

        Same(String method) {
            super(CallbacksTest.class.getClassLoader());
            this.named = type("lib/Named", method);
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            return name.equals("lib/Named.class") ? new ByteArrayInputStream(named) : super.getResourceAsStream(name);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Same;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    /**
     * Groovy writes two methods into a class for a method of a trait: one with the type of the class, which calls the
     * code of the trait, and one with the erased type, which calls the first.
     */
    @Test
    void aBridgeToAMethodOfATraitOfALibraryIsNoCallback() throws Exception {
        assertEquals(Set.of(), new Callbacks(project()).of(withTrait("lib/Entity"), library("lib/Entity", "save")));
    }

    /** The code of a trait of the project is code of the project, and a library that calls it may keep the result. */
    @Test
    void aBridgeToAMethodOfATraitOfTheProjectIsACallback() throws Exception {
        String trait = OfTheProject.class.getName().replace('.', '/');

        assertEquals(Set.of("save()Ljava/lang/Object;"),
                new Callbacks(project()).of(withTrait(trait), library("lib/Entity", "save")));
    }

    private static byte[] withTrait(String trait) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "a/Sub", null, "java/lang/Object", new String[] {"lib/Entity"});
        MethodVisitor typed = writer.visitMethod(Opcodes.ACC_PUBLIC, "save", "()La/Sub;", null, null);
        AnnotationVisitor bridge = typed.visitAnnotation("Lorg/codehaus/groovy/transform/trait/Traits$TraitBridge;", true);
        bridge.visit("traitClass", Type.getObjectType(trait));
        bridge.visit("desc", "()Ljava/lang/Object;");
        bridge.visitEnd();
        returnNull(typed);
        returnNull(writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_BRIDGE | Opcodes.ACC_SYNTHETIC, "save",
                "()Ljava/lang/Object;", null, null));
        return writer.toByteArray();
    }

    /**
     * Compiled Groovy code, because the methods named call are in the closures of statically compiled code only. A
     * window around such a closure would put everything that runs inside of it into the boot set.
     */
    @Test
    void aClosureThatTheCompilerWroteIsNoCallback() throws Exception {
        List<Path> roots = new ArrayList<>();
        for (String root : System.getProperty("sample.classes").split(File.pathSeparator)) {
            roots.add(Path.of(root));
        }
        List<URL> urls = new ArrayList<>();
        for (String library : System.getProperty("sample.libraries").split(File.pathSeparator)) {
            urls.add(Path.of(library).toUri().toURL());
        }
        ProjectClasses samples = new ProjectClasses(roots);
        Callbacks callbacks = new Callbacks(samples);
        int closuresWithCall = 0;
        try (URLClassLoader libraries = new URLClassLoader(urls.toArray(new URL[0]), getClass().getClassLoader())) {
            for (String name : samples.names()) {
                if (name.startsWith("sample/StaticClosures$_")) {
                    byte[] classFile = Files.readAllBytes(samples.files(name).getFirst());
                    closuresWithCall += EntryInstrumenter.methods(classFile).stream()
                            .anyMatch(method -> method.startsWith("call(")) ? 1 : 0;
                    assertEquals(Set.of(), callbacks.of(classFile, libraries), name);
                }
            }
            byte[] own = Files.readAllBytes(samples.files("sample/StaticClosures$OwnClosure").getFirst());
            assertEquals(Set.of("call()Ljava/lang/Object;"), callbacks.of(own, libraries));
        }
        assertTrue(closuresWithCall > 0, "the compiler writes a method named call into a closure");
    }

    /** Such a getter has no code that an edit could change, and it calls nothing. */
    @Test
    void aGetterThatTheCompilerWroteForAFieldIsNoCallback() throws Exception {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "a/Sub", null, "java/lang/Object", new String[] {"lib/Entity"});
        getter(writer, "getName", true, "a/Sub");
        getter(writer, "getTitle", false, "a/Sub");
        getter(writer, "getOther", true, "a/Other");
        returnNull(generated(writer.visitMethod(Opcodes.ACC_PUBLIC, "getCode", "()Ljava/lang/Object;", null, null)));

        assertEquals(Set.of("getTitle()Ljava/lang/Object;", "getOther()Ljava/lang/Object;", "getCode()Ljava/lang/Object;"),
                new Callbacks(project()).of(writer.toByteArray(),
                        library("lib/Entity", "getName", "getTitle", "getOther", "getCode")));
    }

    private static void getter(ClassWriter writer, String name, boolean generated, String owner) {
        MethodVisitor method = writer.visitMethod(Opcodes.ACC_PUBLIC, name, "()Ljava/lang/Object;", null, null);
        if (generated) {
            generated(method);
        }
        method.visitCode();
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitFieldInsn(Opcodes.GETFIELD, owner, "field", "Ljava/lang/Object;");
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();
    }

    private static MethodVisitor generated(MethodVisitor method) {
        method.visitAnnotation("Lgroovy/transform/Generated;", true).visitEnd();
        return method;
    }

    private static void returnNull(MethodVisitor method) {
        method.visitCode();
        method.visitInsn(Opcodes.ACONST_NULL);
        method.visitInsn(Opcodes.ARETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();
    }

    /** A loader that has an interface of a library with these methods. */
    private ClassLoader library(String name, String... methods) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE, name, null,
                "java/lang/Object", null);
        for (String method : methods) {
            writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, method, "()Ljava/lang/Object;", null, null)
                    .visitEnd();
        }
        byte[] bytes = writer.toByteArray();
        return new ClassLoader(getClass().getClassLoader()) {
            @Override
            public InputStream getResourceAsStream(String resource) {
                return resource.equals(name + ".class") ? new ByteArrayInputStream(bytes)
                        : super.getResourceAsStream(resource);
            }
        };
    }

    private static byte[] type(String name, String method) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE, name, null,
                "java/lang/Object", null);
        writer.visitMethod(Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, method, "()Ljava/lang/Object;", null, null)
                .visitEnd();
        return writer.toByteArray();
    }

    private Set<String> callbacks(Class<?> type) throws IOException, URISyntaxException {
        try (InputStream in = type.getResourceAsStream('/' + type.getName().replace('.', '/') + ".class")) {
            return new Callbacks(project()).of(in.readAllBytes(), type.getClassLoader());
        }
    }

    private ProjectClasses project() throws IOException, URISyntaxException {
        return new ProjectClasses(List.of(Path.of(getClass().getProtectionDomain().getCodeSource().getLocation().toURI())));
    }

    private static void declare(ClassWriter writer, int access, String name, String descriptor) {
        MethodVisitor method = writer.visitMethod(access, name, descriptor, null, null);
        method.visitCode();
        method.visitInsn(descriptor.endsWith("V") ? Opcodes.RETURN : Opcodes.ACONST_NULL);
        if (!descriptor.endsWith("V")) {
            method.visitInsn(Opcodes.ARETURN);
        }
        method.visitMaxs(1, 1);
        method.visitEnd();
    }
}
