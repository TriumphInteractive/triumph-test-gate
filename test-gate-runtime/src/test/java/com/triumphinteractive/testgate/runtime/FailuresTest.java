package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;

import org.junit.jupiter.api.Test;

class FailuresTest {

    /** An exception that is not of the JDK may do anything when it is asked for its text. */
    static final class Own extends RuntimeException {

        private static final long serialVersionUID = 1L;

        @Override
        public String getMessage() {
            throw new AssertionError("An exception of the application was asked for its message");
        }

        @Override
        public String toString() {
            throw new AssertionError("An exception of the application was asked for its text");
        }
    }

    @Test
    void anExceptionOfTheJdkIsDescribedByItsText() {
        assertEquals("java.io.IOException: closed", Failures.text(new IOException("closed")));
        assertEquals("java.sql.SQLException: gone", Failures.text(new java.sql.SQLException("gone")));
    }

    @Test
    void anotherExceptionIsNamedByItsClass() {
        assertEquals(Own.class.getName(), Failures.text(new Own()));
    }
}
