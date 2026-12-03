package vn.hamhoc.common.config;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

@Validated
@ConfigurationProperties(prefix = "hamhoc.jwt")
public record JwtProperties(
        String secret,
        String issuer,
        Duration accessTtl,
        Duration refreshTtl,
        @NotNull Duration guestRefreshTtl
) {
    @AssertTrue(message = "HAMHOC_JWT_SECRET is required and must contain at least 32 UTF-8 bytes")
    public boolean isSecretValid() {
        return secret != null
                && !secret.isBlank()
                && secret.getBytes(StandardCharsets.UTF_8).length >= 32;
    }
}