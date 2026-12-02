package vn.hamhoc.common.security;

import java.util.UUID;

public record AuthUser(UUID userId, String role, boolean guest) {
}