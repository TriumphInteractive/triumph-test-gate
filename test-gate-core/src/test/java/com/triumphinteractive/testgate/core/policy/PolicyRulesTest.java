package com.triumphinteractive.testgate.core.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class PolicyRulesTest {

    private static final PolicyRuleContributor SPRING = new PolicyRuleContributor() {
        @Override
        public String adapter() {
            return "spring-boot";
        }

        @Override
        public List<PolicyRule> rules() {
            return List.of(new PolicyRule("spring-boot:config", "**/application*.yml", "Configuration."),
                    new PolicyRule("spring-boot:security", "**/*SecurityConfig.java", "Security."));
        }
    };

    @Test
    void coreRulesCoverBuildLogicOfRootAndProject() {
        List<PolicyRule> rules = PolicyRules.load("apps/web", Set.of(), List.of(), List.of());
        for (String path : List.of("build.gradle", "apps/web/build.gradle.kts", "gradle/libs.versions.toml",
                "apps/web/gradle/x.toml", "buildSrc/A.java", "build-logic/b/C.java", "gradle.lockfile",
                "gradle.properties", "gradlew", "src/main/resources/META-INF/services/x", ".test-gate/config.json",
                "apps/web/.test-gate/x")) {
            assertTrue(matches(rules, path), path);
        }
        assertFalse(matches(rules, "src/main/java/a/gradle/B.java"));
        assertFalse(matches(rules, "src/main/resources/application.yml"));
    }

    /** No test runs the code of such a file: what the build does and what the user says still counts. */
    @Test
    void onlyBuildLogicAndTheUserHaveASayAboutSourcesOfUnrelatedProjects() {
        List<PolicyRule> rules = combine(Set.of("spring-boot"), List.of(), List.of("other/src/main/java/shared/**"))
                .stream().filter(PolicyRules::appliesToUnrelated).toList();
        for (String path : List.of("buildSrc/src/main/groovy/Conventions.groovy",
                "other/src/main/java/shared/Word.java")) {
            assertTrue(matches(rules, path), path);
        }
        String springOnly = "other/src/main/java/security/WebSecurityConfig.java";
        assertTrue(matches(combine(Set.of("spring-boot"), List.of(), List.of()), springOnly));
        assertFalse(matches(rules, springOnly));
    }

    @Test
    void adapterRulesApplyOnlyToEnabledAdapters() {
        assertTrue(matches(combine(Set.of("spring-boot"), List.of(), List.of()), "a/application.yml"));
        assertFalse(matches(combine(Set.of(), List.of(), List.of()), "a/application.yml"));
    }

    @Test
    void enabledAdapterWithoutRulesIsAnError() {
        assertThrows(IllegalArgumentException.class,
                () -> PolicyRules.load("", Set.of("grails"), List.of(), List.of()));
    }

    @Test
    void rulesAreDisabledByIdAndUnknownIdsAreErrors() {
        assertFalse(matches(combine(Set.of("spring-boot"), List.of("spring-boot:config"), List.of()),
                "a/application.yml"));
        assertFalse(matches(combine(Set.of(), List.of("core:gradle-files"), List.of()), "build.gradle"));
        assertThrows(IllegalArgumentException.class, () -> combine(Set.of(), List.of("core:typo"), List.of()));
    }

    @Test
    void userGlobsAreAdded() {
        List<PolicyRule> rules = combine(Set.of(), List.of(), List.of("**/security/**"));
        assertTrue(matches(rules, "src/main/java/a/security/Login.java"));
        assertEquals(PolicyRules.USER_RULE, rules.getLast().id());
        assertThrows(IllegalArgumentException.class, () -> combine(Set.of(), List.of(), List.of("*.{a,b}")));
    }

    private static List<PolicyRule> combine(Set<String> adapters, List<String> disabled, List<String> user) {
        return PolicyRules.combine("", adapters, List.of(SPRING), disabled, user);
    }

    private static boolean matches(List<PolicyRule> rules, String path) {
        return rules.stream().anyMatch(rule -> Glob.of(rule.glob()).matches(path));
    }
}
