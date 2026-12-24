package com.triumphinteractive.testgate.core.selection;

import java.util.List;

/**
 * Machine-readable explanation.
 *
 * @param code    stable upper-case code, for example {@code BOOT_METHOD_CHANGED}
 * @param subject node, file, or test that the reason is about
 * @param message one sentence for humans
 * @param path    shortest chain of nodes from the change to the subject; empty if there is none
 */
public record Reason(String code, String subject, String message, List<String> path) {
}
