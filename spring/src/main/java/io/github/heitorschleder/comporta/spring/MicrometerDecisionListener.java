package io.github.heitorschleder.comporta.spring;

import io.github.heitorschleder.comporta.Decision;
import io.micrometer.core.instrument.MeterRegistry;

/** Counts {@code comporta.decisions} by {@code rule} and {@code outcome} (allowed, denied, degraded). */
final class MicrometerDecisionListener implements DecisionListener {

    private final MeterRegistry registry;

    MicrometerDecisionListener(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public void onDecision(String rule, Decision decision) {
        String outcome = decision.degraded() ? "degraded" : decision.allowed() ? "allowed" : "denied";
        registry.counter("comporta.decisions", "rule", rule, "outcome", outcome).increment();
    }
}
