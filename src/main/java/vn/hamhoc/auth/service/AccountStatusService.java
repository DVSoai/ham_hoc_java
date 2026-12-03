package vn.hamhoc.auth.service;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.hamhoc.auth.model.entity.UserEntity;
import vn.hamhoc.auth.repository.RefreshTokenRepository;
import vn.hamhoc.auth.repository.UserRepository;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

@Service
public class AccountStatusService {

    private final UserRepository users;
    private final RefreshTokenRepository tokens;
    private final Clock clock;

    public AccountStatusService(UserRepository users, RefreshTokenRepository tokens, Clock clock) {
        this.users = users;
        this.tokens = tokens;
        this.clock = clock;
    }

    @Transactional
    public void lock(UUID userId, String reason, Instant until) {
        if (reason == null || reason.isBlank() || reason.length() > 255) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Cần cung cấp lý do khóa tài khoản");
        }
        Instant now = clock.instant();
        if (users.lockAccount(userId, reason, until, now) != 1) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
        tokens.revokeAllForUser(userId, now);
    }

    @Transactional
    public void unlock(UUID userId) {
        if (users.unlockAccount(userId, clock.instant(), false) != 1) {
            throw new ApiException(ErrorCode.CONFLICT);
        }
    }

    // Login and refresh already hold the account row lock and their transaction.
    public UserEntity unlockIfExpired(UserEntity user, Instant now) {
        if (user != null && "locked".equals(user.status())
                && users.unlockAccount(user.id(), now, true) == 1) {
            return users.findById(user.id());
        }
        return user;
    }
}
