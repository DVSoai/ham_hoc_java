package vn.hamhoc.auth.model.entity;

import java.time.Instant;
import java.util.UUID;

public record UserEntity(
        UUID id,
        String role,
        boolean guest,
        String status,
        String timezone,
        Instant createdAt
) {
}