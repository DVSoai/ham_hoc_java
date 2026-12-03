package vn.hamhoc.auth.service.impl;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.hamhoc.auth.mail.PasswordResetDelivery;
import vn.hamhoc.auth.model.entity.DeviceEntity;
import vn.hamhoc.auth.model.entity.RefreshTokenEntity;
import vn.hamhoc.auth.model.entity.UserEntity;
import vn.hamhoc.auth.model.resp.GuestResp;
import vn.hamhoc.auth.model.resp.TokenResp;
import vn.hamhoc.auth.repository.DeviceRepository;
import vn.hamhoc.auth.repository.EmailAuthRepository;
import vn.hamhoc.auth.repository.RefreshTokenRepository;
import vn.hamhoc.auth.repository.UserRepository;
import vn.hamhoc.auth.service.AuthService;
import vn.hamhoc.common.config.JwtProperties;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;
import vn.hamhoc.common.security.AuthUser;
import vn.hamhoc.common.security.JwtService;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

@Service
public class AuthServiceImpl implements AuthService {

    private static final String DEFAULT_TIMEZONE = "Asia/Ho_Chi_Minh";
    private static final String LEARNER_ROLE = "learner";
    private static final Duration RESET_TTL = Duration.ofMinutes(30);

    private final UserRepository userRepository;
    private final DeviceRepository deviceRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final JwtService jwtService;
    private final JwtProperties jwtProperties;
    private final Clock clock;
    private final EmailAuthRepository emailAuth;
    private final PasswordEncoder passwords;
    private final ApplicationEventPublisher events;
    private final String dummyPasswordHash;

    public AuthServiceImpl(
            UserRepository userRepository,
            DeviceRepository deviceRepository,
            RefreshTokenRepository refreshTokenRepository,
            JwtService jwtService,
            JwtProperties jwtProperties,
            Clock clock,
            EmailAuthRepository emailAuth,
            PasswordEncoder passwords,
            ApplicationEventPublisher events
    ) {
        this.userRepository = userRepository;
        this.deviceRepository = deviceRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.jwtService = jwtService;
        this.jwtProperties = jwtProperties;
        this.clock = clock;
        this.emailAuth = emailAuth;
        this.passwords = passwords;
        this.events = events;
        this.dummyPasswordHash = passwords.encode(RefreshTokenCodec.generate());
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
        // Serialize session changes with login, logout, password reset and deletion.
        UUID userId = userRepository.lockByRefreshTokenHash(tokenHash);
        if (userId == null) {
            throw invalidRefresh();
        }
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

    @Override
    @Transactional
    public void upgradeEmail(UUID userId, String email, String password) {
        String normalizedEmail = normalizeEmail(email);
        String hash = encodePassword(password);
        UserEntity user = requireActiveUser(userId);
        if (!user.guest()) {
            throw new ApiException(ErrorCode.CONFLICT, "Tài khoản đã được nâng cấp");
        }

        try {
            emailAuth.upgradeGuest(userId, normalizedEmail, hash);
            emailAuth.insertIdentity(UUID.randomUUID(), userId, normalizedEmail);
        } catch (DuplicateKeyException conflict) {
            throw new ApiException(ErrorCode.IDENTITY_IN_USE);
        }
    }

    @Override
    @Transactional
    public TokenResp login(String email, String password, String platform, String appVersion) {
        validateDevice(platform, appVersion);
        validatePasswordBytes(password);
        String normalizedEmail = normalizeEmail(email);
        var credential = emailAuth.findCredential(normalizedEmail);
        String hash = credential == null ? dummyPasswordHash : credential.passwordHash();
        if (!passwords.matches(password, hash) || credential == null) {
            throw new ApiException(ErrorCode.INVALID_CREDENTIALS);
        }

        UserEntity user = userRepository.lockById(credential.userId());
        if (!isActive(user) || !Objects.equals(credential, emailAuth.findCredential(normalizedEmail))) {
            throw new ApiException(ErrorCode.INVALID_CREDENTIALS);
        }

        Instant now = clock.instant();
        UUID deviceId = UUID.randomUUID();
        deviceRepository.insert(new DeviceEntity(deviceId, user.id(), platform, appVersion, now));
        userRepository.updateLastActiveAt(user.id(), now);
        String refreshToken = RefreshTokenCodec.generate();
        refreshTokenRepository.insert(newRefreshToken(user.id(), deviceId, refreshToken, now));
        return issueTokens(new AuthUser(user.id(), user.role(), false), refreshToken);
    }

    @Override
    @Transactional
    public void forgotPassword(String email) {
        String normalizedEmail = normalizeEmail(email);
        var credential = emailAuth.findCredential(normalizedEmail);
        if (credential == null || !isActive(userRepository.lockById(credential.userId()))) {
            return;
        }

        Instant now = clock.instant();
        String token = RefreshTokenCodec.generate();
        emailAuth.invalidateResets(credential.userId(), now);
        emailAuth.insertReset(UUID.randomUUID(), credential.userId(),
                RefreshTokenCodec.hash(token), now.plus(RESET_TTL));
        events.publishEvent(new PasswordResetDelivery.Requested(normalizedEmail, token));
    }

    @Override
    @Transactional
    public void resetPassword(String token, String password) {
        validatePasswordBytes(password);
        String tokenHash = RefreshTokenCodec.hash(token);
        UUID userId = emailAuth.findResetUser(tokenHash);
        if (userId == null || !isActive(userRepository.lockById(userId))) {
            throw new ApiException(ErrorCode.RESET_TOKEN_INVALID);
        }

        Instant now = clock.instant();
        if (emailAuth.consumeReset(userId, tokenHash, now) != 1) {
            throw new ApiException(ErrorCode.RESET_TOKEN_INVALID);
        }

        emailAuth.updatePassword(userId, passwords.encode(password));
        emailAuth.invalidateResets(userId, now);
        refreshTokenRepository.revokeAllForUser(userId, now);
    }

    @Override
    @Transactional
    public void logout(UUID userId, String refreshToken, boolean allDevices) {
        requireActiveUser(userId);
        Instant now = clock.instant();
        if (allDevices) {
            refreshTokenRepository.revokeAllForUser(userId, now);
            return;
        }

        if (refreshToken == null || refreshToken.isBlank()) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Cần cung cấp mã làm mới của thiết bị");
        }
        UUID deviceId = refreshTokenRepository.findDeviceForUser(
                RefreshTokenCodec.hash(refreshToken), userId);
        if (deviceId == null) {
            throw invalidRefresh();
        }
        refreshTokenRepository.revokeAllActiveForDevice(deviceId, now);
    }

    private UserEntity requireActiveUser(UUID userId) {
        UserEntity user = userRepository.lockById(userId);
        if (!isActive(user)) {
            throw new ApiException(ErrorCode.UNAUTHORIZED);
        }
        return user;
    }

    private static boolean isActive(UserEntity user) {
        return user != null && "active".equals(user.status());
    }

    private static String normalizeEmail(String email) {
        String normalized = email.toLowerCase(Locale.ROOT);
        if (normalized.length() > 255 || normalized.indexOf(0) >= 0) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Email không hợp lệ");
        }
        return normalized;
    }

    private String encodePassword(String password) {
        validatePasswordBytes(password);
        return passwords.encode(password);
    }

    private static void validatePasswordBytes(String password) {
        if (password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED,
                    "Mật khẩu không được dài quá 72 byte");
        }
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
        validateDevice(platform, appVersion);
        if (timezone.length() > 40 || !ZoneId.getAvailableZoneIds().contains(timezone)) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Múi giờ không hợp lệ");
        }
    }

    private void validateDevice(String platform, String appVersion) {
        if (!"android".equals(platform) && !"ios".equals(platform)) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED,
                    "Nền tảng ứng dụng phải là android hoặc ios");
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