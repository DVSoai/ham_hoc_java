package vn.hamhoc.auth.service.impl;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CaffeineLoginAttemptLimiterTest {

    @Test
    void locksEachScopeIndependentlyAndReleasesAfterFifteenMinutes() {
        var clock = mock(Clock.class);
        var now = Instant.parse("2026-12-03T00:00:00Z");
        when(clock.instant()).thenReturn(now);
        var limiter = new CaffeineLoginAttemptLimiter(clock);

        for (int attempt = 1; attempt <= 10; attempt++) {
            assertThat(limiter.recordFailure("email@example.com", "192.0.2." + attempt))
                    .isEqualTo(attempt == 10);
            assertThat(limiter.recordFailure("other" + attempt + "@example.com", "198.51.100.1"))
                    .isEqualTo(attempt == 10);
        }
        assertThat(limiter.isLocked("email@example.com", "192.0.2.50")).isTrue();
        assertThat(limiter.isLocked("new@example.com", "198.51.100.1")).isTrue();
        assertThat(limiter.isLocked("new@example.com", "192.0.2.50")).isFalse();

        when(clock.instant()).thenReturn(now.plusSeconds(899));
        assertThat(limiter.isLocked("email@example.com", "198.51.100.1")).isTrue();
        when(clock.instant()).thenReturn(now.plusSeconds(900));
        assertThat(limiter.isLocked("email@example.com", "198.51.100.1")).isFalse();
        assertThat(limiter.recordFailure("email@example.com", "198.51.100.1")).isFalse();
    }
}
