package vn.hamhoc.user.service.impl;

import org.springframework.stereotype.Service;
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

    public MeServiceImpl(MeRepository repository, Clock clock) {
        this.repository = repository;
        this.heartRegen = new HeartRegen(clock);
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
}