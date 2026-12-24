package com.triumphinteractive.testgate.core.policy;

/**
 * Forces a full run if a changed file matches.
 *
 * @param id     stable identifier that a user can disable, for example {@code spring-boot:application-config}
 * @param glob   matched against the repository-relative path. {@code *} stays within a path segment and {@code **}
 *               crosses segments, including none
 * @param reason one sentence for humans
 */
public record PolicyRule(String id, String glob, String reason) {
}
