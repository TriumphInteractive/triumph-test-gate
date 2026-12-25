package com.triumphinteractive.testgate.core.policy;

import java.util.regex.Pattern;

/**
 * Matches repository-relative paths. {@code *} stays within a path segment and {@code **} crosses segments, including
 * none, so {@code a/**} also matches {@code a} itself. Everything else is literal and case-sensitive.
 *
 * <p>Syntax that other glob dialects know and this one does not is rejected: read as literal text, the pattern would
 * silently match nothing.
 */
public final class Glob {

    private final String pattern;
    private final Pattern regex;

    private Glob(String pattern, Pattern regex) {
        this.pattern = pattern;
        this.regex = regex;
    }

    /** @throws IllegalArgumentException if the pattern can never match, or uses unsupported syntax */
    public static Glob of(String pattern) {
        if (pattern.isBlank() || pattern.startsWith("/") || pattern.endsWith("/") || pattern.contains("//")) {
            throw new IllegalArgumentException("Glob '" + pattern
                    + "' must be a path relative to the repository root, without a trailing slash");
        }
        if (!pattern.equals(pattern.strip())) {
            throw new IllegalArgumentException("Glob '" + pattern + "' begins or ends with white space");
        }
        for (String segment : pattern.split("/")) {
            // Paths of the repository are in their normal form, so such a pattern would silently match nothing.
            if (segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("Glob '" + pattern + "' has the segment '" + segment
                        + "': write the path without it");
            }
        }
        for (int i = 0; i < pattern.length(); i++) {
            if ("?{}[]\\!".indexOf(pattern.charAt(i)) >= 0) {
                throw new IllegalArgumentException("Glob '" + pattern + "' uses '" + pattern.charAt(i)
                        + "': only * and ** are supported");
            }
        }
        return new Glob(pattern, Pattern.compile(regex(pattern), Pattern.DOTALL));
    }

    public boolean matches(String path) {
        return regex.matcher(path).matches();
    }

    @Override
    public String toString() {
        return pattern;
    }

    private static String regex(String glob) {
        StringBuilder out = new StringBuilder();
        int at = 0;
        while (at < glob.length()) {
            boolean segmentStart = at == 0 || glob.charAt(at - 1) == '/';
            if (segmentStart && glob.startsWith("**/", at)) {
                out.append("(?:.*/)?");
                at += 3;
            } else if (glob.startsWith("/**", at) && at + 3 == glob.length()) {
                out.append("(?:/.*)?");
                at += 3;
            } else if (glob.startsWith("**", at)) {
                out.append(".*");
                at += 2;
            } else if (glob.charAt(at) == '*') {
                out.append("[^/]*");
                at++;
            } else {
                // A whole character: one outside of the basic plane takes two units of the string, and a pattern
                // with the two quoted one by one matches nothing.
                int end = glob.offsetByCodePoints(at, 1);
                out.append(Pattern.quote(glob.substring(at, end)));
                at = end;
            }
        }
        return out.toString();
    }
}
