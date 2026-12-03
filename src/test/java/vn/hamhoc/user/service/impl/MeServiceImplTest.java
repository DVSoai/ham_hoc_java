package vn.hamhoc.user.service.impl;

import org.junit.jupiter.api.Test;
import vn.hamhoc.auth.repository.EmailAuthRepository;
import vn.hamhoc.auth.repository.RefreshTokenRepository;
import vn.hamhoc.auth.repository.UserRepository;
import vn.hamhoc.user.repository.MeRepository;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MeServiceImplTest {

    @Test
    void deletingAccountClearsIdentityAndCodesAndRevokesSessions() {
        var now = Instant.parse("2026-12-02T08:00:00Z");
        var userId = UUID.randomUUID();
        var users = mock(UserRepository.class);
        var tokens = mock(RefreshTokenRepository.class);
        var email = mock(EmailAuthRepository.class);
        var service = new MeServiceImpl(mock(MeRepository.class),
                Clock.fixed(now, ZoneOffset.UTC), users, tokens, email);
        when(users.markDeleted(userId, now)).thenReturn(1);

        service.deleteMe(userId);

        var writes = inOrder(users, email, tokens);
        writes.verify(users).markDeleted(userId, now);
        writes.verify(email).deleteIdentities(userId);
        writes.verify(email).deleteCodes(userId);
        writes.verify(tokens).revokeAllForUser(userId, now);
    }
}
