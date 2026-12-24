package com.triumphinteractive.testgate.spring.graph;

import java.util.ArrayList;
import java.util.List;

import com.triumphinteractive.testgate.core.policy.PolicyRule;
import com.triumphinteractive.testgate.core.policy.PolicyRuleContributor;

/**
 * Files that configure the whole application context, so that no test selection can be trusted after a change.
 *
 * <p>Every glob has its own identifier, because a user disables rules by identifier.
 */
public final class SpringBootPolicyRuleContributor implements PolicyRuleContributor {

    private static final String CONFIG = "Application configuration is read by every application context.";
    private static final String LOGGING = "The logging configuration applies to every test JVM.";
    private static final String MIGRATION = "A database migration changes the schema that every context starts with.";
    private static final String SECURITY = "Security rules apply to requests of any test.";
    private static final String LAYOUT = "A shared layout is part of most pages.";

    @Override
    public String adapter() {
        return SpringBootGraphContributor.ADAPTER;
    }

    @Override
    public List<PolicyRule> rules() {
        List<PolicyRule> rules = new ArrayList<>();
        for (String extension : List.of("properties", "yml", "yaml")) {
            add(rules, "application-" + extension, "**/application*." + extension, CONFIG);
            add(rules, "bootstrap-" + extension, "**/bootstrap*." + extension, CONFIG);
        }
        add(rules, "logback", "**/logback*.xml", LOGGING);
        add(rules, "logback-groovy", "**/logback*.groovy", LOGGING);
        add(rules, "log4j2", "**/log4j2*", LOGGING);
        add(rules, "meta-inf-spring", "**/META-INF/spring/**", "Auto-configuration lists decide which beans exist.");
        add(rules, "spring-factories", "**/META-INF/spring.factories", "Spring factories run while a context starts.");
        add(rules, "flyway-migrations", "**/db/migration/**", MIGRATION);
        add(rules, "liquibase-changelogs", "**/db/changelog/**", MIGRATION);
        add(rules, "sql", "**/*.sql", "SQL scripts change the data or schema that every context starts with.");
        add(rules, "security-package", "**/security/**", SECURITY);
        for (String extension : List.of("java", "groovy", "kt")) {
            add(rules, "security-config-" + extension, "**/*SecurityConfig*." + extension, SECURITY);
        }
        add(rules, "layout-directory", "**/templates/layout/**", LAYOUT);
        add(rules, "layouts-directory", "**/templates/layouts/**", LAYOUT);
        add(rules, "layout-file", "**/templates/**/layout.*", LAYOUT);
        return List.copyOf(rules);
    }

    private static void add(List<PolicyRule> rules, String id, String glob, String reason) {
        rules.add(new PolicyRule(SpringBootGraphContributor.ADAPTER + ":" + id, glob, reason));
    }
}
