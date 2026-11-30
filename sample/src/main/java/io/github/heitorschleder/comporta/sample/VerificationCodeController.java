package io.github.heitorschleder.comporta.sample;

import io.github.heitorschleder.comporta.Decision;
import io.github.heitorschleder.comporta.RedisRateLimiter;
import io.github.heitorschleder.comporta.SlidingWindow;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Issues verification codes, at most 3 per phone number in any 10 minutes across all instances. The limit is
 * keyed by the phone number from the body, which a URL rule cannot see, so it is applied in code.
 *
 * <p>Sandbox: the code is returned in the response instead of being sent by SMS.
 */
@RestController
class VerificationCodeController {

    static final SlidingWindow PER_PHONE = SlidingWindow.of("verification-codes", 3, Duration.ofMinutes(10));

    record CodeRequest(@NotNull @Pattern(regexp = "\\+?[0-9]{10,15}", message = "must be 10 to 15 digits") String phone) {}

    record CodeResponse(String code, boolean sandbox, String note, String instance) {}

    private final RedisRateLimiter limiter;
    private final String instance;
    private final SecureRandom random = new SecureRandom();

    VerificationCodeController(RedisRateLimiter limiter, @Value("${sample.instance-name}") String instance) {
        this.limiter = limiter;
        this.instance = instance;
    }

    @PostMapping("/api/verification-codes")
    ResponseEntity<?> issue(@Valid @RequestBody CodeRequest request) {
        // Keeps raw phone numbers out of Redis keys and dumps. This is not anonymisation: the number space is small
        // enough to brute-force an unsalted SHA-256. A production service would use an HMAC with a secret key.
        Decision decision = limiter.tryAcquire(PER_PHONE, sha256(request.phone().replace("+", "")));
        if (!decision.allowed()) {
            return refused(decision);
        }
        String code = String.format("%06d", random.nextInt(1_000_000));
        return ResponseEntity.status(HttpStatus.CREATED).body(new CodeResponse(
                code, true, "Sandbox: the code is returned instead of sent.", instance));
    }

    private static ResponseEntity<ProblemDetail> refused(Decision decision) {
        if (decision.degraded()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(
                    HttpStatus.SERVICE_UNAVAILABLE, "Rate limiter unavailable.");
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).header("Retry-After", "1").body(problem);
        }
        long seconds = Math.max(1, (decision.retryAfter().toMillis() + 999) / 1000);
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS,
                "Too many verification codes for this phone. Retry in " + seconds + " s.");
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header("Retry-After", Long.toString(seconds))
                .body(problem);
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
