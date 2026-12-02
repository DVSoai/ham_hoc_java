package vn.hamhoc.user.model.resp;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.UUID;

public record MeResp(
        UUID id,
        boolean isGuest,
        @JsonInclude(JsonInclude.Include.ALWAYS) String displayName,
        String role,
        String timezone,
        Settings settings,
        Stats stats,
        Wallet wallet
) {
    public record Settings(
            int dailyGoalXp,
            boolean reminderEnabled,
            String reminderTime,
            boolean soundEnabled
    ) {
    }

    public record Stats(int totalXp, int streakCurrent, int streakBest) {
    }

    public record Wallet(
            int gems,
            int hearts,
            int heartsMax,
            @JsonInclude(JsonInclude.Include.ALWAYS) Instant nextHeartAt
    ) {
    }
}