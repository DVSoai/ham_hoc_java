package vn.hamhoc.user.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import vn.hamhoc.auth.repository.EmailAuthRepository;
import vn.hamhoc.auth.repository.UserRepository;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

@Component
public class AccountCleanup {

    private final UserRepository users;
    private final EmailAuthRepository emailAuth;
    private final Clock clock;
    private final Duration retention;

    public AccountCleanup(UserRepository users, EmailAuthRepository emailAuth, Clock clock,
                          @Value("${hamhoc.account.purge-after:P30D}") Duration retention) {
        if (retention.isNegative()) {
            throw new IllegalArgumentException("hamhoc.account.purge-after must not be negative");
        }
        this.users = users;
        this.emailAuth = emailAuth;
        this.clock = clock;
        this.retention = retention;
    }

    @Scheduled(cron = "0 0 * * * *")
    @Transactional
    public void purge() {
        Instant now = clock.instant();
        emailAuth.purgeCodes(now.minus(Duration.ofDays(1)));
        users.purgeDeleted(now.minus(retention));
    }
}
