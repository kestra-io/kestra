package io.kestra.core.events;

import java.util.regex.Pattern;

/**
 * Validation and matching rules for event types and for the type patterns of Event triggers and WaitForEvent tasks.
 */
public final class EventTypes {

    public static final String TYPE_REGEX = "^[a-z0-9_]+(\\.[a-z0-9_]+)+$";

    private static final Pattern VALID = Pattern.compile(TYPE_REGEX);
    private static final Pattern VALID_PATTERN_BASE = Pattern.compile("^[a-z0-9_]+(\\.[a-z0-9_]+)*$");
    private static final String RESERVED_PREFIX = "kestra.";
    private static final String INTERNAL_PREFIX = "kestra.internal.";
    private static final String WILDCARD_SUFFIX = ".*";

    private EventTypes() {
    }

    public static boolean isValid(String type) {
        return type != null && VALID.matcher(type).matches();
    }

    public static boolean isValidPattern(String pattern) {
        if (pattern == null) {
            return false;
        }
        if (pattern.endsWith(WILDCARD_SUFFIX)) {
            String base = pattern.substring(0, pattern.length() - WILDCARD_SUFFIX.length());
            return VALID_PATTERN_BASE.matcher(base).matches() && !isReserved(base + ".");
        }
        return isValid(pattern) && !isReserved(pattern + ".");
    }

    public static boolean isReserved(String type) {
        return type != null && type.startsWith(RESERVED_PREFIX);
    }

    public static boolean isInternal(String type) {
        return type != null && type.startsWith(INTERNAL_PREFIX);
    }

    public static boolean matches(String pattern, String type) {
        if (pattern == null || type == null) {
            return false;
        }
        if (pattern.endsWith(WILDCARD_SUFFIX)) {
            String prefix = pattern.substring(0, pattern.length() - 1);
            return type.length() > prefix.length() && type.startsWith(prefix);
        }
        return pattern.equals(type);
    }
}
