package vn.hamhoc.user.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

public final class HeartRegen {

    private static final Duration INTERVAL = Duration.ofHours(4);

    private final Clock clock;

    public HeartRegen(Clock clock) {
        this.clock = clock;
    }

    public Result calculate(int storedHearts, int maxHearts, Instant syncedAt) {
        if (storedHearts >= maxHearts) {
            return new Result(maxHearts, null);
        }

        long elapsedSeconds = Duration.between(syncedAt, clock.instant()).getSeconds();
        long recoveredHearts = Math.max(0L, elapsedSeconds) / INTERVAL.getSeconds();
        int currentHearts = (int) Math.min(maxHearts, storedHearts + recoveredHearts);

        if (currentHearts == maxHearts) {
            return new Result(currentHearts, null);
        }

        Instant nextHeartAt = syncedAt.plus(INTERVAL.multipliedBy(recoveredHearts + 1));
        return new Result(currentHearts, nextHeartAt);
    }

    public record Result(int hearts, Instant nextHeartAt) {
    }
}