package vn.hamhoc.auth.model.entity;

import java.time.Instant;
import java.util.UUID;

public record DeviceEntity(
        UUID id,
        UUID userId,
        String platform,
        String appVersion,
        Instant lastSeenAt
) {
}