package com.triumphinteractive.testgate.core.policy;

import java.util.List;

/** Default escalation rules of an adapter. Found with {@link java.util.ServiceLoader}. */
public interface PolicyRuleContributor {

    /** Adapter that owns these rules. They apply only if the request enables that adapter. */
    String adapter();

    List<PolicyRule> rules();
}
