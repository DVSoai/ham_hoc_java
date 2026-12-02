package vn.hamhoc.user.service;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class HeartRegenTest {

    private static final Instant SYNCED_AT = Instant.parse("2026-12-02T00:00:00Z");

    @Test
    void staysAtZeroBeforeFourHours() {
        var result = at("2026-12-02T03:59:59Z").calculate(0, 5, SYNCED_AT);

        assertThat(result.hearts()).isZero();
        assertThat(result.nextHeartAt()).isEqualTo(Instant.parse("2026-12-02T04:00:00Z"));
    }

    @Test
    void recoversOneHeartAtExactlyFourHours() {
        var result = at("2026-12-02T04:00:00Z").calculate(0, 5, SYNCED_AT);

        assertThat(result.hearts()).isEqualTo(1);
        assertThat(result.nextHeartAt()).isEqualTo(Instant.parse("2026-12-02T08:00:00Z"));
    }

    @Test
    void keepsThePartialIntervalWhenCalculatingTheNextHeart() {
        var result = at("2026-12-02T09:00:00Z").calculate(0, 5, SYNCED_AT);

        assertThat(result.hearts()).isEqualTo(2);
        assertThat(result.nextHeartAt()).isEqualTo(Instant.parse("2026-12-02T12:00:00Z"));
    }

    @Test
    void capsRecoveryAtMaximum() {
        var result = at("2026-12-02T09:00:00Z").calculate(4, 5, SYNCED_AT);

        assertThat(result.hearts()).isEqualTo(5);
        assertThat(result.nextHeartAt()).isNull();
    }

    @Test
    void alreadyFullWalletHasNoNextRecoveryTime() {
        var result = at("2026-12-02T01:00:00Z").calculate(5, 5, SYNCED_AT);

        assertThat(result.hearts()).isEqualTo(5);
        assertThat(result.nextHeartAt()).isNull();
    }

    private static HeartRegen at(String now) {
        return new HeartRegen(Clock.fixed(Instant.parse(now), ZoneOffset.UTC));
    }
}