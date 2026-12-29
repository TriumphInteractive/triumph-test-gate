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

    /** The state is from a moment before the stack. */
    @Test
    void whoIsParkedByNowWaits() {
        for (String method : new String[] {"park", "parkNanos", "wait0", "sleepNanos"}) {
            StackTraceElement[] stack = {new StackTraceElement("java.lang.VirtualThread", method, null, 1),
                new StackTraceElement("app.Report", "run", null, 1)};
            assertTrue(OpenWindows.mayWait(stack, false, false), method);
        }
    }

    /** The lock of the recorder is held for a moment only, and nothing of the application is in it. */
    @Test
    void whoOpensOrClosesAWindowWaitsForNobody() {
        assertFalse(waits(true, true, "com.triumphinteractive.testgate.runtime.RecorderState", "app.Report"));
        assertFalse(waits(true, true, "java.lang.Object", "com.triumphinteractive.testgate.runtime.ContextLoads",
                "org.library.Client"));
    }

    @Test
    void whoIsInAClientMayHaveAskedForWorkThatBeganLater() {
        for (String type : new String[] {"okhttp3.RealCall", "org.springframework.web.client.RestTemplate",
                "org.library.HttpClient", "sun.nio.ch.Net"}) {
            assertTrue(waits(false, true, "java.util.HashMap", "org.library.Buffer", type, "app.Report"));
            assertFalse(waits(false, false, "java.util.HashMap", "org.library.Buffer", type, "app.Report"));
        }
    }

    /** A test can be the server itself, and a client of a broker gets what any thread sends. */
    @Test
    void whoReadsFromTheNetworkMayWaitForAnyWork() {
        assertTrue(waits(false, false, "sun.nio.ch.NioSocketImpl", "redis.clients.jedis.Connection", "app.Report"));
        assertTrue(waits(false, false, "sun.nio.ch.SocketChannelImpl", "app.Report"));
        assertTrue(waits(false, false, "sun.nio.ch.NioSocketImpl", "sun.net.www.http.HttpClient", "app.Report"));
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
