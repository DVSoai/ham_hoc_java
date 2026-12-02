package vn.hamhoc.user.repository;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.Instant;
import java.time.LocalTime;
import java.util.UUID;

@Mapper
public interface MeRepository {

    ProfileRow findByUserId(@Param("userId") UUID userId);

    record ProfileRow(
            UUID id,
            boolean guest,
            String displayName,
            String role,
            String timezone,
            int dailyGoalXp,
            boolean reminderEnabled,
            LocalTime reminderTime,
            boolean soundEnabled,
            int totalXp,
            int streakCurrent,
            int streakBest,
            int gems,
            int hearts,
            int heartsMax,
            Instant heartsSyncedAt
    ) {
    }
}