package com.triumphinteractive.testgate.buildchecks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CentralCheckerTest {

    private static final Pattern INCLUDE = Pattern.compile("^include '([^']+)'", Pattern.MULTILINE);
    private static final Set<String> UNPUBLISHED = Set.of("test-gate-fixtures", "docs-site");

    @TempDir
    Path temp;

    @Test
    void checksAllPublishedModulesAndPluginPomDependenciesAndRejectsMissingOnes() throws Exception {
        String repoRoot = System.getProperty("testgate.repoRoot");
        assertTrue(repoRoot != null && !repoRoot.isBlank(), "testgate.repoRoot property must be set");
        String settings = Files.readString(Path.of(repoRoot, "settings.gradle"), StandardCharsets.UTF_8);
        SortedSet<String> published = new TreeSet<>();
        Matcher matcher = INCLUDE.matcher(settings);
        while (matcher.find()) {
            String module = matcher.group(1);
            if (!UNPUBLISHED.contains(module)) {
                published.add(module);
            }
        }
        assertFalse(published.isEmpty(), "settings.gradle includes no published modules.");

        Path pom = temp.resolve("plugin.pom");
        Files.writeString(pom, """
                <project>
                  <version>9.8.7-RC1</version>
                  <dependencies>
                    <dependency>
                      <groupId>example</groupId>
                      <artifactId>pom-dependency</artifactId>
                      <version>2.0</version>
                    </dependency>
                  </dependencies>
                </project>
                """, StandardCharsets.UTF_8);

        List<String> requested = new ArrayList<>();
        AtomicReference<String> missingSegment = new AtomicReference<>("");
        AtomicReference<String> missingSuffix = new AtomicReference<>("");
        AtomicReference<Integer> redirectStatus = new AtomicReference<>(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requested.add(path);
            int status = 200;
            if (redirectStatus.get() != 0) {
                status = redirectStatus.get();
                exchange.getResponseHeaders().add("Location", "https://example.invalid/redirect");
            } else if (!missingSegment.get().isEmpty() && path.contains("/" + missingSegment.get() + "/")
                    && (missingSuffix.get().isEmpty() || path.endsWith(missingSuffix.get()))) {
                status = 404;
            }
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

            List<String> results = CentralChecker.checkPlugin(
                    "com.triumphinteractive.testgate", "9.8.7-RC1", published, pom, baseUrl);
            assertEquals(published.size() + 1, results.size());
            for (String module : published) {
                assertTrue(requested.stream().anyMatch(path -> path.endsWith("/" + module + "-9.8.7-RC1.pom")),
                        "Missing POM check for " + module + ": " + requested);
                assertTrue(requested.stream().anyMatch(path -> path.endsWith("/" + module + "-9.8.7-RC1.jar")),
                        "Missing JAR check for " + module + ": " + requested);
            }
            assertTrue(requested.stream().anyMatch(path -> path.contains("/pom-dependency/2.0/pom-dependency-2.0.pom")),
                    "Plugin POM dependencies were not checked: " + requested);

            for (String module : published) {
                missingSegment.set(module);
                missingSuffix.set(".pom");
                IllegalStateException pomFailure = assertThrows(IllegalStateException.class,
                        () -> CentralChecker.checkPlugin(
                                "com.triumphinteractive.testgate", "9.8.7-RC1", published, pom, baseUrl));
                assertTrue(pomFailure.getMessage().contains(module + ":9.8.7-RC1 returned HTTP 404"),
                        "Unavailable module POM did not fail: " + pomFailure.getMessage());

                missingSuffix.set(".jar");
                IllegalStateException jarFailure = assertThrows(IllegalStateException.class,
                        () -> CentralChecker.checkPlugin(
                                "com.triumphinteractive.testgate", "9.8.7-RC1", published, pom, baseUrl));
                assertTrue(jarFailure.getMessage().contains(module + ":9.8.7-RC1 returned HTTP 404"),
                        "Unavailable module JAR did not fail: " + jarFailure.getMessage());
            }
            missingSuffix.set("");

            // Redirects are not followed and must fail.
            missingSegment.set("");
            redirectStatus.set(302);
            IllegalStateException redirectFailure = assertThrows(IllegalStateException.class,
                    () -> CentralChecker.checkPlugin(
                            "com.triumphinteractive.testgate", "9.8.7-RC1", published, pom, baseUrl));
            assertTrue(redirectFailure.getMessage().contains("returned HTTP 302"), redirectFailure.getMessage());
            redirectStatus.set(0);

            // Snapshots, mismatched POM versions, and invalid coordinates are rejected.
            IllegalStateException snapshotFailure = assertThrows(IllegalStateException.class,
                    () -> CentralChecker.checkPlugin(
                            "com.triumphinteractive.testgate", "1.0.0-SNAPSHOT", published, pom, baseUrl));
            assertTrue(snapshotFailure.getMessage().contains("release version"), snapshotFailure.getMessage());

            IllegalStateException mismatchFailure = assertThrows(IllegalStateException.class,
                    () -> CentralChecker.checkPlugin(
                            "com.triumphinteractive.testgate", "9.8.8", published, pom, baseUrl));
            assertTrue(mismatchFailure.getMessage().contains("differs from effective version"),
                    mismatchFailure.getMessage());

            IllegalStateException invalidCoord = assertThrows(IllegalStateException.class,
                    () -> CentralChecker.checkCoordinates(List.of("bad:coord:${unresolved}"), baseUrl));
            assertTrue(invalidCoord.getMessage().contains("invalid or unresolved Maven coordinate"),
                    invalidCoord.getMessage());
        } finally {
            server.stop(0);
        }
    }
}
