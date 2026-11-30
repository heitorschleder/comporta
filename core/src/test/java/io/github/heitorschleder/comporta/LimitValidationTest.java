package io.github.heitorschleder.comporta;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class LimitValidationTest {

    @Test
    void emissionIntervalIsPeriodOverTokens() {
        assertThat(TokenBucket.of("api", 10, 5, Duration.ofSeconds(1)).emissionIntervalMicros()).isEqualTo(200_000);
    }

    @Test
    void emissionIntervalIsAtLeastOneMicrosecond() {
        assertThat(TokenBucket.of("api", 10, 5_000_000, Duration.ofSeconds(1)).emissionIntervalMicros()).isEqualTo(1);
    }

    @Test
    void slidingWindowCapacityIsItsLimit() {
        assertThat(SlidingWindow.of("otp", 3, Duration.ofMinutes(10)).capacity()).isEqualTo(3);
    }

    @Test
    void rejectsBadNames() {
        assertThatIllegalArgumentException().isThrownBy(() -> TokenBucket.of("has space", 1, 1, Duration.ofSeconds(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> TokenBucket.of("", 1, 1, Duration.ofSeconds(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> SlidingWindow.of("a{b}", 1, Duration.ofSeconds(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> SlidingWindow.of("x".repeat(65), 1, Duration.ofSeconds(1)));
    }

    @Test
    void rejectsNonPositiveNumbers() {
        assertThatIllegalArgumentException().isThrownBy(() -> TokenBucket.of("api", 0, 1, Duration.ofSeconds(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> TokenBucket.of("api", 1, 0, Duration.ofSeconds(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> TokenBucket.of("api", 1, 1, Duration.ZERO));
        assertThatIllegalArgumentException().isThrownBy(() -> SlidingWindow.of("otp", 0, Duration.ofSeconds(1)));
        assertThatIllegalArgumentException().isThrownBy(() -> SlidingWindow.of("otp", 1, Duration.ofNanos(999_999)));
    }
}
