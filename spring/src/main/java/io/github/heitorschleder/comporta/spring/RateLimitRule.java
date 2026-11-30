package io.github.heitorschleder.comporta.spring;

import io.github.heitorschleder.comporta.Limit;
import io.github.heitorschleder.comporta.SlidingWindow;
import io.github.heitorschleder.comporta.TokenBucket;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.server.RequestPath;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/** A validated {@link ComportaProperties.Rule}, ready to match requests. */
record RateLimitRule(Limit limit, PathPattern path, Set<String> methods, String clientKeyHeader) {

    boolean matches(HttpServletRequest request) {
        if (!methods.isEmpty() && !methods.contains(request.getMethod())) {
            return false;
        }
        // Same parsing as Spring MVC: context path removed, segments decoded for matching.
        RequestPath requestPath = RequestPath.parse(request.getRequestURI(), request.getContextPath());
        return path.matches(requestPath.pathWithinApplication());
    }

    /**
     * Turns properties into rules.
     *
     * @throws IllegalStateException naming the offending {@code comporta.rules[i]}, so startup fails with a message
     *                               that points at the configuration line
     */
    static List<RateLimitRule> compile(List<ComportaProperties.Rule> rules) {
        List<RateLimitRule> compiled = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (int i = 0; i < rules.size(); i++) {
            ComportaProperties.Rule rule = rules.get(i);
            String where = "comporta.rules[" + i + "] (" + rule.name() + "): ";
            try {
                if (rule.path() == null || rule.path().isBlank()) {
                    throw new IllegalArgumentException("path is required");
                }
                if ((rule.tokenBucket() == null) == (rule.slidingWindow() == null)) {
                    throw new IllegalArgumentException("set exactly one of token-bucket or sliding-window");
                }
                Limit limit = rule.tokenBucket() != null
                        ? TokenBucket.of(rule.name(), rule.tokenBucket().capacity(), rule.tokenBucket().refillTokens(),
                                rule.tokenBucket().refillPeriod())
                        : SlidingWindow.of(rule.name(), rule.slidingWindow().limit(), rule.slidingWindow().window());
                if (!names.add(rule.name())) {
                    throw new IllegalArgumentException("duplicate name");
                }
                Set<String> methods = new HashSet<>();
                rule.methods().forEach(method -> methods.add(method.trim().toUpperCase(Locale.ROOT)));
                if (methods.contains("GET")) {
                    // Spring MVC serves HEAD with the GET handler, so HEAD does the same work and shares the budget.
                    methods.add("HEAD");
                }
                String header = rule.clientKeyHeader() == null || rule.clientKeyHeader().isBlank()
                        ? null : rule.clientKeyHeader().trim();
                compiled.add(new RateLimitRule(limit, PathPatternParser.defaultInstance.parse(rule.path()),
                        Set.copyOf(methods), header));
            } catch (RuntimeException e) {
                throw new IllegalStateException(where + e.getMessage());
            }
        }
        return List.copyOf(compiled);
    }
}
