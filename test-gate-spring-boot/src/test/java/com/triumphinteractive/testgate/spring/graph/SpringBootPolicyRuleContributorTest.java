package com.triumphinteractive.testgate.spring.graph;

import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.ServiceLoader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.triumphinteractive.testgate.core.policy.PolicyRule;
import com.triumphinteractive.testgate.core.policy.PolicyRuleContributor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpringBootPolicyRuleContributorTest {

    private final List<PolicyRule> rules = ServiceLoader.load(PolicyRuleContributor.class).stream()
            .map(ServiceLoader.Provider::get).filter(SpringBootPolicyRuleContributor.class::isInstance)
            .findFirst().orElseThrow().rules();

    @Test
    void identifiersAreUniqueAndEveryRuleHasAReason() {
        assertEquals(rules.size(), new HashSet<>(rules.stream().map(PolicyRule::id).toList()).size());
        assertTrue(rules.stream().allMatch(rule -> rule.id().startsWith("spring-boot:") && rule.reason().endsWith(".")));
    }

    @ParameterizedTest
    @CsvSource({
            "src/main/resources/application.yml, application-yml",
            "app/src/test/resources/config/application-test.properties, application-properties",
            "src/main/resources/bootstrap.yaml, bootstrap-yaml",
            "src/main/resources/logback-spring.xml, logback",
            "src/main/resources/log4j2.properties, log4j2",
            "src/main/resources/META-INF/spring/x.imports, meta-inf-spring",
            "src/main/resources/META-INF/spring.factories, spring-factories",
            "src/main/resources/db/migration/V1__init.sql, flyway-migrations",
            "src/main/resources/db/changelog/main.yaml, liquibase-changelogs",
            "src/main/resources/schema.sql, sql",
            "src/main/java/app/security/Tokens.java, security-package",
            "src/main/java/app/WebSecurityConfig.java, security-config-java",
            "src/main/resources/templates/layouts/main.html, layouts-directory",
            "src/main/resources/templates/shop/layout.ftlh, layout-file"})
    void matchesFrameworkFiles(String path, String id) {
        assertTrue(matching(path).contains("spring-boot:" + id), () -> path + " only matches " + matching(path));
    }

    @ParameterizedTest
    @CsvSource({"src/main/java/app/OrderService.java", "src/main/resources/templates/orders/list.html",
            "src/main/java/app/ApplicationForm.java"})
    void leavesOrdinaryFilesAlone(String path) {
        assertEquals(List.of(), matching(path));
    }

    private List<String> matching(String path) {
        // The JDK's glob does not let "**/" match nothing, so a leading directory stands in for it.
        return rules.stream().filter(rule -> List.of(rule.glob(), rule.glob().replace("/**/", "/")).stream()
                        .anyMatch(glob -> FileSystems.getDefault().getPathMatcher("glob:" + glob).matches(Path.of("x", path))))
                .map(PolicyRule::id).toList();
    }
}
