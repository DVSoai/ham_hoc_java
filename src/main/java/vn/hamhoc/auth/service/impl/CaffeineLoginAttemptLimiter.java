package vn.hamhoc.auth.service.impl;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Component;
import vn.hamhoc.auth.service.LoginAttemptLimiter;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

@Component
public class CaffeineLoginAttemptLimiter implements LoginAttemptLimiter {

    private static final Duration WINDOW = Duration.ofMinutes(15);
    private static final int LIMIT = 10;

    private record Key(boolean email, String value) {}
    private record Attempts(Instant windowEnds, int count, Instant lockedUntil) {
        boolean locked(Instant now) {
            return lockedUntil != null && now.isBefore(lockedUntil);
        }
    }

    private final Clock clock;
    private final Cache<Key, Attempts> attempts = Caffeine.newBuilder()
            .maximumSize(100_000)
            .expireAfterWrite(WINDOW.multipliedBy(2))
            .build();

    CaffeineLoginAttemptLimiter(Clock clock) {
        this.clock = clock;
    }

    @Override
    public boolean isLocked(String email, String ip) {
        Instant now = clock.instant();
        return isLocked(new Key(true, email), now) || isLocked(new Key(false, ip), now);
    }

    @Override
    public boolean recordFailure(String email, String ip) {
        Instant now = clock.instant();
        boolean emailLocked = recordFailure(new Key(true, email), now);
        boolean ipLocked = recordFailure(new Key(false, ip), now);
        return emailLocked || ipLocked;
    }

    @Override
    public boolean isIpLocked(String ip) {
        return isLocked(new Key(false, ip), clock.instant());
    }

    @Override
    public boolean recordIpFailure(String ip) {
        return recordFailure(new Key(false, ip), clock.instant());
    }

    @Override
    public void clearEmail(String email) {
        attempts.invalidate(new Key(true, email));
    }

    private boolean isLocked(Key key, Instant now) {
        Attempts entry = attempts.getIfPresent(key);
        return entry != null && entry.locked(now);
    }

    private boolean recordFailure(Key key, Instant now) {
        return attempts.asMap().compute(key, (ignored, previous) -> {
            if (previous == null || (!previous.locked(now) && !now.isBefore(previous.windowEnds()))) {
                return new Attempts(now.plus(WINDOW), 1, null);
            }
            if (previous.locked(now)) {
                return previous;
            }
            int count = previous.count() + 1;
            return new Attempts(previous.windowEnds(), count, count >= LIMIT ? now.plus(WINDOW) : null);
        }).locked(now);
    }
}
