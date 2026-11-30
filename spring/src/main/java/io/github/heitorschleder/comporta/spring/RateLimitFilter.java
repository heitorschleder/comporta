package io.github.heitorschleder.comporta.spring;

import io.github.heitorschleder.comporta.Decision;
import io.github.heitorschleder.comporta.RedisRateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Applies the first {@link RateLimitRule} that matches a request. Matched responses carry {@code RateLimit-Limit},
 * {@code RateLimit-Remaining} and {@code RateLimit-Reset} (seconds until the full budget is back); a refused
 * request gets 429 with {@code Retry-After} and a problem+json body. When Redis is unreachable and the failure
 * policy denies, the answer is 503: the client did nothing wrong.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private final RedisRateLimiter limiter;
    private final List<RateLimitRule> rules;
    private final List<DecisionListener> listeners;

    RateLimitFilter(RedisRateLimiter limiter, List<RateLimitRule> rules, List<DecisionListener> listeners) {
        this.limiter = limiter;
        this.rules = rules;
        this.listeners = listeners;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        RateLimitRule rule = rules.stream().filter(r -> r.matches(request)).findFirst().orElse(null);
        if (rule == null) {
            chain.doFilter(request, response);
            return;
        }
        String name = rule.limit().name();
        Decision decision = limiter.tryAcquire(rule.limit(), clientKey(rule, request));
        listeners.forEach(listener -> listener.onDecision(name, decision));

        if (!decision.degraded()) {
            // Without Redis there is no budget to report; made-up numbers would mislead clients.
            response.setHeader("RateLimit-Limit", Long.toString(decision.limit()));
            response.setHeader("RateLimit-Remaining", Long.toString(decision.remaining()));
            response.setHeader("RateLimit-Reset", Long.toString(ceilSeconds(decision.resetAfter())));
        }
        if (decision.allowed()) {
            chain.doFilter(request, response);
        } else if (decision.degraded()) {
            problem(response, HttpStatus.SERVICE_UNAVAILABLE, 1, "Rate limiter unavailable.");
        } else {
            long retryAfter = Math.max(1, ceilSeconds(decision.retryAfter()));
            problem(response, HttpStatus.TOO_MANY_REQUESTS, retryAfter,
                    "Rate limit '" + name + "' exceeded. Retry in " + retryAfter + " s.");
        }
    }

    /**
     * The client's IP, or a SHA-256 of the configured header so credentials such as API keys never appear in Redis.
     * The IP is {@code getRemoteAddr()}: behind a proxy, let Spring Boot resolve it
     * ({@code server.forward-headers-strategy}) rather than trusting a client-supplied {@code X-Forwarded-For}.
     */
    private static String clientKey(RateLimitRule rule, HttpServletRequest request) {
        if (rule.clientKeyHeader() != null) {
            String value = request.getHeader(rule.clientKeyHeader());
            if (value != null && !value.isBlank()) {
                return "h:" + sha256(value);
            }
        }
        return "ip:" + request.getRemoteAddr();
    }

    private static void problem(HttpServletResponse response, HttpStatus status, long retryAfter, String detail)
            throws IOException {
        response.setStatus(status.value());
        response.setHeader("Retry-After", Long.toString(retryAfter));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        // Rule names are restricted to [A-Za-z0-9._-], so the detail needs no JSON escaping.
        response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"" + status.getReasonPhrase()
                + "\",\"status\":" + status.value() + ",\"detail\":\"" + detail + "\"}");
    }

    private static long ceilSeconds(Duration duration) {
        long seconds = duration.getSeconds();
        return duration.getNano() > 0 ? seconds + 1 : seconds;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
