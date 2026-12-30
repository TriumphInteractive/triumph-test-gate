package com.triumphinteractive.testgate.core.policy;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;

/** The escalation rules that apply to one plan. */
public final class PolicyRules {

    /** Identifier of every rule from {@code alwaysFullRun}. */
    public static final String USER_RULE = "user:always-full-run";
    private static final String META_INF = "core:meta-inf";

    private PolicyRules() {
    }

    /**
     * Core rules, rules of the enabled adapters, and user rules, without the disabled ones.
     *
     * @param projectPath repository-relative path of the project directory; empty for the root
     * @throws IllegalArgumentException for a disabled id that no rule has, or an enabled adapter without rules
     */
    public static List<PolicyRule> load(String projectPath, Set<String> adapters, Collection<String> disabled,
            Collection<String> alwaysFullRun) {
        List<PolicyRuleContributor> contributors = new ArrayList<>();
        ServiceLoader.load(PolicyRuleContributor.class, PolicyRules.class.getClassLoader()).forEach(contributors::add);
        return combine(projectPath, adapters, contributors, disabled, alwaysFullRun);
    }

    static List<PolicyRule> combine(String projectPath, Set<String> adapters, List<PolicyRuleContributor> contributors,
            Collection<String> disabled, Collection<String> alwaysFullRun) {
        List<PolicyRule> active = new ArrayList<>(core(projectPath));
        Set<String> known = new TreeSet<>();
        Set<String> withoutRules = new TreeSet<>(adapters);
        for (PolicyRuleContributor contributor : contributors) {
            contributor.rules().forEach(rule -> known.add(rule.id()));
            if (adapters.contains(contributor.adapter())) {
                active.addAll(contributor.rules());
                withoutRules.remove(contributor.adapter());
            }
        }
        if (!withoutRules.isEmpty()) {
            throw new ConfigurationException("adapters", "No policy rules found for the enabled adapters "
                    + withoutRules + ": the adapter is not on the class path");
        }
        active.forEach(rule -> known.add(rule.id()));
        for (String id : disabled) {
            if (!known.contains(id)) {
                throw new ConfigurationException("policy.disabledRules", "Cannot disable the unknown policy rule '"
                        + id + "'. Known rules: " + String.join(", ", known));
            }
        }
        active.removeIf(rule -> disabled.contains(rule.id()));
        for (String glob : alwaysFullRun) {
            active.add(new PolicyRule(USER_RULE, glob, "The build configuration asks for a full run."));
        }
        active.forEach(rule -> Glob.of(rule.glob()));
        return List.copyOf(active);
    }

    static List<PolicyRule> core(String projectPath) {
        List<PolicyRule> rules = new ArrayList<>();
        String build = "Build logic decides what is compiled and tested.";
        rules.add(new PolicyRule("core:gradle-files", "**/*.gradle", build));
        rules.add(new PolicyRule("core:gradle-files", "**/*.gradle.*", build));
        rules.add(new PolicyRule("core:gradle-files", "**/gradlew", build));
        rules.add(new PolicyRule("core:gradle-files", "**/gradlew.bat", build));
        rules.add(new PolicyRule("core:gradle-properties", "**/gradle.properties", build));
        rules.add(new PolicyRule("core:lock-files", "**/*.lockfile", "Dependency versions can change any behavior."));
        rules.add(new PolicyRule("core:lock-files", "**/*.lock", "Dependency versions can change any behavior."));
        rules.add(new PolicyRule(META_INF, "**/META-INF/**", "Services and frameworks are discovered from it."));
        for (String prefix : projectPath.isEmpty() ? List.of("") : List.of("", projectPath + "/")) {
            rules.add(new PolicyRule("core:gradle-directory", prefix + "gradle/**", build));
            rules.add(new PolicyRule("core:build-logic", prefix + "buildSrc/**", build));
            rules.add(new PolicyRule("core:build-logic", prefix + "build-logic/**", build));
            rules.add(new PolicyRule("core:test-gate-files", prefix + ".test-gate/**",
                    "It configures the gate itself."));
        }
        // Last, so that a catalog in gradle/ keeps the rule that names it.
        rules.add(new PolicyRule("core:gradle-files", "**/*.versions.toml", build));
        return rules;
    }

    /**
     * Whether a rule holds for a file of a project that no gated test task uses. Such a file is on no class path, so
     * only the build itself and the user have a say about it.
     */
    public static boolean appliesToUnrelated(PolicyRule rule) {
        return rule.id().equals(USER_RULE) || rule.id().startsWith("core:") && !rule.id().equals(META_INF);
    }
}
