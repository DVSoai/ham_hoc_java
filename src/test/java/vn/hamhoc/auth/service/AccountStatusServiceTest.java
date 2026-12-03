package vn.hamhoc.auth.service;

import org.junit.jupiter.api.Test;
import vn.hamhoc.auth.model.entity.UserEntity;
import vn.hamhoc.auth.repository.RefreshTokenRepository;
import vn.hamhoc.auth.repository.UserRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AccountStatusServiceTest {

    @Test
    void locksRevokesAndRestoresAccountManuallyOrAfterExpiry() {
        var users = mock(UserRepository.class);
        var tokens = mock(RefreshTokenRepository.class);
        Instant now = Instant.parse("2026-12-03T00:00:00Z");
        var service = new AccountStatusService(users, tokens, Clock.fixed(now, ZoneOffset.UTC));
        var id = UUID.randomUUID();
        var until = now.plusSeconds(60);
        when(users.lockAccount(id, "review", until, now)).thenReturn(1);
        service.lock(id, "review", until);
        verify(tokens).revokeAllForUser(id, now);

        when(users.unlockAccount(id, now, false)).thenReturn(1);
        service.unlock(id);
        verify(users).unlockAccount(id, now, false);

        var locked = new UserEntity(id, "learner", false, "locked", "UTC", now);
        var active = new UserEntity(id, "learner", false, "active", "UTC", now);
        when(users.unlockAccount(id, now, true)).thenReturn(0, 1);
        when(users.findById(id)).thenReturn(active);
        assertThat(service.unlockIfExpired(locked, now)).isEqualTo(locked);
        assertThat(service.unlockIfExpired(locked, now)).isEqualTo(active);
    }
}
