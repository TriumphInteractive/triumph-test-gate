package com.triumphinteractive.testgate.core.selection;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TestFamilyTest {

    /** A class that no test task runs, with one annotation somewhere in it. */
    private static GraphFixture withAnnotation(String annotation) {
        return new GraphFixture().test(":test", "p/OtherTest").put("p/SomeTest", "src/test/java/p/SomeTest.java", true)
                .annotate("p/SomeTest", annotation);
    }

    private static boolean left(GraphFixture graph) {
        return TestFamily.leftTestsBehind("p.SomeTest", graph.data(null));
    }

    /** The compiler of Spock marks each feature method, and it marks every specification, also one without any. */
    @ParameterizedTest
    @CsvSource({
        "org/junit/jupiter/api/Test, true",
        "org/junit/jupiter/params/ParameterizedTest, true",
        "org/junit/Test, true",
        "org/spockframework/runtime/model/FeatureMetadata, true",
        "org/spockframework/runtime/model/SpecMetadata, false",
        "org/junit/jupiter/api/BeforeEach, false",
        "p/Unknown, false"})
    void annotationThatMakesATestCertainlyIsOneLeftBehind(String annotation, boolean expected) {
        assertEquals(expected, left(withAnnotation(annotation)));
    }

    @Test
    void annotationOfTheProjectCountsForWhatItCarries() {
        GraphFixture graph = withAnnotation("p/SlowTest");
        assertEquals(false, left(graph.copy().put("p/SlowTest", "src/test/java/p/SlowTest.java", true)));
        assertEquals(true, left(graph.put("p/SlowTest", "src/test/java/p/SlowTest.java", true)
                .annotate("p/SlowTest", "org/junit/jupiter/api/Test")));
    }

    /** Neither the JDK nor the runtime of Groovy declares a test. */
    @ParameterizedTest
    @CsvSource({"java/util/ArrayList, false", "groovy/lang/GroovyObject, false", "q/Contract, true"})
    void typeOfALibraryCanDeclareTests(String supertype, boolean expected) {
        GraphFixture graph = withAnnotation("java/lang/Deprecated").supertypes("p/SomeTest", "p/Middle")
                .put("p/Middle", "src/test/java/p/Middle.java", true).supertypes("p/Middle", supertype);
        assertEquals(expected, left(graph));
    }

    @Test
    void testClassThatInheritsRunsThem() {
        GraphFixture graph = withAnnotation("org/junit/jupiter/api/Test").supertypes("p/OtherTest", "p/Middle")
                .put("p/Middle", "src/test/java/p/Middle.java", true);
        assertEquals(true, left(graph));
        assertEquals(false, left(graph.supertypes("p/Middle", "p/SomeTest")));
    }

    /** A test that only uses the class does not run its tests. */
    @Test
    void useIsNoInheritance() {
        assertEquals(true, left(withAnnotation("org/junit/jupiter/api/Test").uses("p/OtherTest", "p/SomeTest")));
    }
}
