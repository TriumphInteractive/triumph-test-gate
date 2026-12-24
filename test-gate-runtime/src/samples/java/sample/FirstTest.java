package sample;

import java.net.URI;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class FirstTest {

    static {
        InStaticInit.hit();
    }

    FirstTest() {
        InField.hit();
    }

    @BeforeAll
    static void beforeAll() {
        InBeforeAll.hit();
    }

    @BeforeEach
    void beforeEach() {
        InBeforeEach.hit();
    }

    @AfterAll
    static void afterAll() {
        InAfterAll.hit();
    }

    @Test
    void test() {
        InTest.hit();
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 22})
    void parameterized(int value) {
        InParameterized.hit();
    }

    @TestFactory
    Stream<DynamicTest> dynamic() {
        return Stream.of(DynamicTest.dynamicTest("elsewhere", URI.create("class:sample.SecondTest"), InDynamic::hit));
    }

    @Nested
    class Inner {
        @Test
        void nested() {
            InNested.hit();
        }
    }
}
