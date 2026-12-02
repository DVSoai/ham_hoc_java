package vn.hamhoc.auth.service.impl;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.hamhoc.auth.model.entity.DeviceEntity;
import vn.hamhoc.auth.model.entity.RefreshTokenEntity;
import vn.hamhoc.auth.model.entity.UserEntity;
import vn.hamhoc.auth.model.resp.GuestResp;
import vn.hamhoc.auth.model.resp.TokenResp;
import vn.hamhoc.auth.repository.DeviceRepository;
import vn.hamhoc.auth.repository.RefreshTokenRepository;
import vn.hamhoc.auth.repository.UserRepository;
import vn.hamhoc.auth.service.AuthService;
import vn.hamhoc.common.config.JwtProperties;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;
import vn.hamhoc.common.security.AuthUser;
import vn.hamhoc.common.security.JwtService;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.UUID;

@Service
public class AuthServiceImpl implements AuthService {

    private static final String DEFAULT_TIMEZONE = "Asia/Ho_Chi_Minh";
    private static final String LEARNER_ROLE = "learner";

    private final UserRepository userRepository;
    private final DeviceRepository deviceRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final JwtService jwtService;
    private final JwtProperties jwtProperties;
    private final Clock clock;

    public AuthServiceImpl(
            UserRepository userRepository,
            DeviceRepository deviceRepository,
            RefreshTokenRepository refreshTokenRepository,
            JwtService jwtService,
            JwtProperties jwtProperties,
            Clock clock
    ) {
        this.userRepository = userRepository;
        this.deviceRepository = deviceRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.jwtService = jwtService;
        this.jwtProperties = jwtProperties;
        this.clock = clock;
    }

    @Override
    @Transactional
    public GuestResp createGuest(String timezone, String platform, String appVersion) {
        String guestTimezone = timezone == null ? DEFAULT_TIMEZONE : timezone;
        validateGuest(guestTimezone, platform, appVersion);

        Instant now = clock.instant();
        UUID userId = UUID.randomUUID();
        UUID deviceId = UUID.randomUUID();

        userRepository.insert(new UserEntity(
                userId, LEARNER_ROLE, true, "active", guestTimezone, now));
        deviceRepository.insert(new DeviceEntity(deviceId, userId, platform, appVersion, now));
        userRepository.insertDefaultSettings(userId);
        userRepository.insertDefaultStats(userId);
        userRepository.insertDefaultWallet(userId, now);

        String refreshToken = RefreshTokenCodec.generate();
        refreshTokenRepository.insert(newRefreshToken(userId, deviceId, refreshToken, now));

        TokenResp tokens = issueTokens(new AuthUser(userId, LEARNER_ROLE, true), refreshToken);
        return new GuestResp(
                tokens.accessToken(),
                tokens.refreshToken(),
                tokens.expiresIn(),
                new GuestResp.GuestUser(userId, true)
        );
    }

    @Override
    @Transactional(noRollbackFor = ReusedRefreshTokenException.class)
    public TokenResp refresh(String refreshToken) {
        if (refreshToken == null || refreshToken.isBlank()) {
            throw invalidRefresh();
        }

        String tokenHash = RefreshTokenCodec.hash(refreshToken);
        UUID deviceId = deviceRepository.lockByRefreshTokenHash(tokenHash);
        if (deviceId == null) {
            throw invalidRefresh();
        }

        RefreshTokenEntity current = refreshTokenRepository.findByHashForUpdate(tokenHash);
        Instant now = clock.instant();
        if (current == null || !now.isBefore(current.expiresAt())) {
            throw invalidRefresh();
        }

        if (current.revokedAt() != null) {
            refreshTokenRepository.revokeAllActiveForDevice(deviceId, now);
            throw new ReusedRefreshTokenException();
        }

        UserEntity user = userRepository.findById(current.userId());
        if (user == null || !"active".equals(user.status())) {
            throw invalidRefresh();
        }

        String nextToken = RefreshTokenCodec.generate();
        RefreshTokenEntity replacement = newRefreshToken(user.id(), deviceId, nextToken, now);
        refreshTokenRepository.insert(replacement);

        if (refreshTokenRepository.revoke(current.id(), replacement.id(), now) != 1) {
            throw invalidRefresh();
        }

        if (deviceRepository.updateLastSeenAt(deviceId, now) != 1
                || userRepository.updateLastActiveAt(user.id(), now) != 1) {
            throw invalidRefresh();
        }

        return issueTokens(new AuthUser(user.id(), user.role(), user.guest()), nextToken);
    }

    private RefreshTokenEntity newRefreshToken(
            UUID userId, UUID deviceId, String rawToken, Instant now
    ) {
        return new RefreshTokenEntity(
                UUID.randomUUID(),
                userId,
                deviceId,
                RefreshTokenCodec.hash(rawToken),
                now.plus(jwtProperties.refreshTtl()),
                null,
                null,
                now
        );
    }

    private TokenResp issueTokens(AuthUser user, String refreshToken) {
        return new TokenResp(
                jwtService.issueAccessToken(user),
                refreshToken,
                jwtProperties.accessTtl().toSeconds()
        );
    }

    private static ApiException invalidRefresh() {
        return new ApiException(ErrorCode.REFRESH_INVALID);
    }

    private void validateGuest(String timezone, String platform, String appVersion) {
        if (!"android".equals(platform) && !"ios".equals(platform)) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED,
                    "Nền tảng ứng dụng phải là android hoặc ios");
        }
        if (timezone.length() > 40 || !ZoneId.getAvailableZoneIds().contains(timezone)) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Múi giờ không hợp lệ");
        }
        if (appVersion != null && appVersion.length() > 20) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED,
                    "Phiên bản ứng dụng không được dài quá 20 ký tự");
        }
    }

    private static final class ReusedRefreshTokenException extends ApiException {

        private ReusedRefreshTokenException() {
            super(ErrorCode.REFRESH_INVALID);
        }
    }
}