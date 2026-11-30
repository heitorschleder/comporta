package io.github.heitorschleder.comporta.spring;

import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Matches when at least one {@code comporta.rules[i]} is configured, whatever it contains. */
class OnRulesCondition extends SpringBootCondition {

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        boolean any = Binder.get(context.getEnvironment())
                .bind("comporta.rules", Bindable.listOf(ComportaProperties.Rule.class))
                .map(rules -> !rules.isEmpty())
                .orElse(false);
        return any ? ConditionOutcome.match("comporta.rules configured")
                : ConditionOutcome.noMatch("no comporta.rules configured");
    }
}
