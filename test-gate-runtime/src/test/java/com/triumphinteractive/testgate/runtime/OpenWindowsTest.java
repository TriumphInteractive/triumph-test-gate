package com.triumphinteractive.testgate.runtime;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** What the stack of a thread with an open window says. {@link RecorderStateTest} has the threads. */
class OpenWindowsTest {

    @Test
    void whoWaitsForAnotherThreadMayWaitForAnyWork() {
        assertTrue(waits(true, true, "java.util.concurrent.locks.LockSupport", "app.Report"));
        assertTrue(waits(true, false, "java.util.concurrent.locks.LockSupport", "app.Report"));
        assertFalse(waits(false, true, "java.util.HashMap", "app.Report"));
    }

    @Test
    void whoIsInAClientMayHaveAskedForWorkThatBeganLater() {
        for (String type : new String[] {"okhttp3.RealCall", "org.springframework.web.client.RestTemplate",
                "org.library.HttpClient", "sun.nio.ch.Net"}) {
            assertTrue(waits(false, true, "java.util.HashMap", "org.library.Buffer", type, "app.Report"));
            assertFalse(waits(false, false, "java.util.HashMap", "org.library.Buffer", type, "app.Report"));
        }
    }

    @Test
    void whoWaitsForAnAnswerFromAServerMayWaitOnlyForWorkThatBeganLater() {
        for (boolean waiting : new boolean[] {false, true}) {
            for (String type : new String[] {"sun.nio.ch.NioSocketImpl", "jdk.internal.net.http.HttpClientImpl"}) {
                assertTrue(waits(waiting, true, "java.lang.Object", type, "org.apache.http.Buffer", "app.Report"));
                assertFalse(waits(waiting, false, "java.lang.Object", type, "org.apache.http.Buffer", "app.Report"));
            }
            assertFalse(waits(waiting, false, "sun.nio.ch.NioSocketImpl", "sun.net.www.http.HttpClient", "app.Report"));
        }
    }

    /** A client of a broker or of a store, or code of the project with a socket. */
    @Test
    void whoReadsAnythingElseFromTheNetworkMayWaitForAnyWork() {
        assertTrue(waits(false, false, "sun.nio.ch.NioSocketImpl", "redis.clients.jedis.Connection", "app.Report"));
        assertTrue(waits(false, false, "sun.nio.ch.SocketChannelImpl", "app.Report"));
    }

    @Test
    void theDriverOfADatabaseWaitsForNoWorkOfTheApplication() {
        assertFalse(waits(false, true, "sun.nio.ch.NioSocketImpl", "org.postgresql.core.VisibleBufferedInputStream"));
        assertFalse(waits(true, true, "java.util.concurrent.CountDownLatch", "com.zaxxer.hikari.pool.HikariPool"));
        // A list or a channel of Redis can be how a request answers.
        assertTrue(waits(false, true, "sun.nio.ch.NioSocketImpl", "redis.clients.jedis.Connection"));
        assertTrue(waits(true, true, "java.util.concurrent.CountDownLatch", "io.lettuce.core.LettuceFutures"));
        assertTrue(waits(false, true, "sun.nio.ch.NioSocketImpl", "org.client.Http", "org.postgresql.Driver"));
    }

    /** It has not started yet, or it is dead. */
    @Test
    void aThreadWithoutAStackMayWait() {
        assertTrue(OpenWindows.mayWaitFor(new Thread(() -> { }), false));
    }

    private static boolean waits(boolean waiting, boolean later, String... types) {
        return OpenWindows.mayWait(Stream.of(types).map(type -> new StackTraceElement(type, "run", null, 1))
                .toArray(StackTraceElement[]::new), waiting, later);
    }
}
