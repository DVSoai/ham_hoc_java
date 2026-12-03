package vn.hamhoc.user.service.impl;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.hamhoc.auth.repository.EmailAuthRepository;
import vn.hamhoc.auth.repository.RefreshTokenRepository;
import vn.hamhoc.auth.repository.UserRepository;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;
import vn.hamhoc.user.model.resp.MeResp;
import vn.hamhoc.user.repository.MeRepository;
import vn.hamhoc.user.service.HeartRegen;
import vn.hamhoc.user.service.MeService;

import java.time.Clock;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;

@Service
public class MeServiceImpl implements MeService {

    private static final DateTimeFormatter REMINDER_FORMAT =
            DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);

    private final MeRepository repository;
    private final HeartRegen heartRegen;

    private final UserRepository users;
    private final RefreshTokenRepository tokens;
    private final Clock clock;
    private final EmailAuthRepository emailAuth;

    public MeServiceImpl(MeRepository repository, Clock clock, UserRepository users,
                         RefreshTokenRepository tokens, EmailAuthRepository emailAuth) {
        this.repository = repository;
        this.heartRegen = new HeartRegen(clock);
        this.users = users;
        this.tokens = tokens;
        this.clock = clock;
        this.emailAuth = emailAuth;
    }

    @Override
    public MeResp getMe(UUID userId) {
        var profile = repository.findByUserId(userId);
        if (profile == null) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }

        var hearts = heartRegen.calculate(
                profile.hearts(), profile.heartsMax(), profile.heartsSyncedAt());

        return new MeResp(
                profile.id(),
                profile.guest(),
                profile.displayName(),
                profile.role(),
                profile.timezone(),
                new MeResp.Settings(
                        profile.dailyGoalXp(),
                        profile.reminderEnabled(),
                        profile.reminderTime().format(REMINDER_FORMAT),
                        profile.soundEnabled()),
                new MeResp.Stats(
                        profile.totalXp(), profile.streakCurrent(), profile.streakBest()),
                new MeResp.Wallet(
                        profile.gems(), hearts.hearts(), profile.heartsMax(), hearts.nextHeartAt())
        );
    }

    @Override
    @Transactional
    public void deleteMe(UUID userId) {
        var now = clock.instant();
        if (users.markDeleted(userId, now) != 1) {
            throw new ApiException(ErrorCode.UNAUTHORIZED);
        }
        emailAuth.deleteEmailIdentity(userId);
        emailAuth.invalidateCodes(userId, "verify", now);
        emailAuth.invalidateCodes(userId, "reset", now);
        tokens.revokeAllForUser(userId, now);
    }
}
