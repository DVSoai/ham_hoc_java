package vn.hamhoc.auth.model.entity;

import java.time.Instant;
import java.util.UUID;

public record RefreshTokenEntity(
        UUID id,
        UUID userId,
        UUID deviceId,
        String tokenHash,
        Instant expiresAt,
        Instant revokedAt,
        UUID replacedBy,
        Instant createdAt
) {
}