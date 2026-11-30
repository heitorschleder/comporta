package io.github.heitorschleder.comporta.spring;

import io.github.heitorschleder.comporta.Decision;

/** Told about every decision {@link RateLimitFilter} makes, e.g. to count them. */
@FunctionalInterface
public interface DecisionListener {

    void onDecision(String rule, Decision decision);
}
