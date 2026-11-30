package io.github.heitorschleder.comporta;

import java.util.regex.Pattern;

/**
 * A named rate limit. The name is part of the Redis key, so two limits with different names never share a budget
 * even for the same client key.
 */
public sealed interface Limit permits TokenBucket, SlidingWindow {

    /** Identifies the limit in Redis keys, headers and metrics. */
    String name();

    /** The most permits one client can take at once: the bucket size or the window's limit. */
    long capacity();

    /** Letters, digits, dot, underscore and hyphen; 1 to 64 characters. */
    static String checkName(String name) {
        if (name == null || !NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Limit name must match " + NAME.pattern() + ", got: " + name);
        }
        return name;
    }

    static long checkPositive(String what, long value) {
        if (value < 1) {
            throw new IllegalArgumentException(what + " must be at least 1, got: " + value);
        }
        return value;
    }

    Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,64}");
}
