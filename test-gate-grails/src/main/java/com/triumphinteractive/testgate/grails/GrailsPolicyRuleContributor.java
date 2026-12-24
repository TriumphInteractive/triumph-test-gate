package com.triumphinteractive.testgate.grails;

import com.triumphinteractive.testgate.core.policy.PolicyRule;
import com.triumphinteractive.testgate.core.policy.PolicyRuleContributor;
import java.util.List;

/** Files that Grails reads or applies for the application as a whole. */
public final class GrailsPolicyRuleContributor implements PolicyRuleContributor {

    @Override
    public String adapter() {
        return GrailsGraphContributor.ADAPTER;
    }

    @Override
    public List<PolicyRule> rules() {
        return List.of(
                new PolicyRule("grails:conf", "**/grails-app/conf/**",
                        "Application configuration affects every context."),
                new PolicyRule("grails:init", "**/grails-app/init/**",
                        "Application and BootStrap classes run while the application starts."),
                new PolicyRule("grails:layouts", "**/grails-app/views/layouts/**",
                        "Layouts decorate pages by convention and configuration."),
                new PolicyRule("grails:migrations", "**/grails-app/migrations/**",
                        "Database migrations change the schema that every context uses."),
                new PolicyRule("grails:i18n", "**/grails-app/i18n/**",
                        "Messages are looked up by codes that are built at run time."),
                new PolicyRule("grails:utils", "**/grails-app/utils/**",
                        "Codecs add methods to all objects without a reference to the codec class."),
                new PolicyRule("grails:url-mappings", "**/grails-app/controllers/**/*UrlMappings.*",
                        "URL mappings decide which controller answers any request."),
                new PolicyRule("grails:interceptors", "**/grails-app/controllers/**/*Interceptor.*",
                        "Interceptors run for requests of controllers that do not refer to them."));
    }
}
