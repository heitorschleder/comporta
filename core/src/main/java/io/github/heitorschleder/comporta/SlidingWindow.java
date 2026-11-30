package io.github.heitorschleder.comporta;

import java.time.Duration;
import java.util.Objects;

/**
 * At most {@code limit} permits in any {@code window}, counted exactly. Suits small, strict budgets such as
 * verification codes or sign-in attempts; memory grows with {@code limit} per client.
 */
public record SlidingWindow(String name, long limit, Duration window) implements Limit {

    public SlidingWindow {
        Limit.checkName(name);
        Limit.checkPositive("limit", limit);
        Objects.requireNonNull(window, "window");
        if (window.toMillis() < 1) {
            throw new IllegalArgumentException("window must be at least 1 ms, got: " + window);
        }
    }

    public static SlidingWindow of(String name, long limit, Duration window) {
        return new SlidingWindow(name, limit, window);
    }

    @Override
    public long capacity() {
        return limit;
    }
}
