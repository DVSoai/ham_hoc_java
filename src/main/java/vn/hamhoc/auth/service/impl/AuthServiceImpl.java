package vn.hamhoc.auth.service.impl;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.hamhoc.auth.mail.EmailCodeDelivery;
import vn.hamhoc.auth.model.entity.DeviceEntity;
import vn.hamhoc.auth.model.entity.RefreshTokenEntity;
import vn.hamhoc.auth.model.entity.UserEntity;
import vn.hamhoc.auth.model.resp.GuestResp;
import vn.hamhoc.auth.model.resp.TokenResp;
import vn.hamhoc.auth.repository.DeviceRepository;
import vn.hamhoc.auth.repository.EmailAuthRepository;
import vn.hamhoc.auth.repository.RefreshTokenRepository;
import vn.hamhoc.auth.service.LoginAttemptLimiter;
import vn.hamhoc.auth.service.AccountStatusService;
import vn.hamhoc.auth.repository.UserRepository;
import vn.hamhoc.auth.service.AuthService;
import vn.hamhoc.common.config.JwtProperties;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;
import vn.hamhoc.common.security.AuthUser;
import vn.hamhoc.common.security.JwtService;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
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
    private static final Duration CODE_TTL = Duration.ofMinutes(10);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String VERIFY = "verify_email";
    private static final String RESET = "reset_password";

    private final UserRepository userRepository;
    private final DeviceRepository deviceRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final JwtService jwtService;
    private final JwtProperties jwtProperties;
    private final Clock clock;
    private final EmailAuthRepository emailAuth;
    private final LoginAttemptLimiter loginAttempts;
    private final AccountStatusService accountStatus;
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
            LoginAttemptLimiter loginAttempts,
            AccountStatusService accountStatus,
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
        this.loginAttempts = loginAttempts;
        this.accountStatus = accountStatus;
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
        refreshTokenRepository.insert(newRefreshToken(userId, deviceId, refreshToken, now, jwtProperties.guestRefreshTtl()));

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

        UserEntity user = accountStatus.unlockIfExpired(userRepository.findById(current.userId()), now);
        if (user == null || !"active".equals(user.status())) {
            throw invalidRefresh();
        }

        String nextToken = RefreshTokenCodec.generate();
        Duration refreshTtl = user.guest() ? jwtProperties.guestRefreshTtl() : jwtProperties.refreshTtl();
        RefreshTokenEntity replacement = newRefreshToken(user.id(), deviceId, nextToken, now, refreshTtl);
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
        requireGuest(userId);
        emailAuth.lockEmail(normalizedEmail);
        rejectIfOwned(normalizedEmail);
        sendCode(userId, normalizedEmail, VERIFY, encodePassword(password), true);
    }

    @Override
    @Transactional(noRollbackFor = {InvalidEmailCodeException.class, ClaimedEmailException.class})
    public void verifyUpgradeEmail(UUID userId, String code) {
        requireGuest(userId);
        Instant now = clock.instant();
        var pending = checkCode(userId, null, VERIFY, code, now);
        emailAuth.lockEmail(pending.email());
        if (emailAuth.findConfirmedOwner(pending.email()) != null) {
            emailAuth.invalidateCodes(userId, VERIFY, now);
            throw new ClaimedEmailException();
        }
        try {
            emailAuth.verifyEmail(userId, pending.email(), pending.passwordHash(), now);
            emailAuth.insertIdentity(UUID.randomUUID(), userId, pending.email(), now);
        } catch (DuplicateKeyException conflict) {
            throw new ApiException(ErrorCode.IDENTITY_IN_USE);
        }
        emailAuth.invalidateCodes(userId, VERIFY, now);
    }

    @Override
    @Transactional
    public void resendUpgradeEmail(UUID userId) {
        requireGuest(userId);
        var pending = emailAuth.findLatestCode(userId, VERIFY);
        if (pending == null) {
            throw new ApiException(ErrorCode.CONFLICT, "Chưa có email chờ xác nhận");
        }
        emailAuth.lockEmail(pending.email());
        rejectIfOwned(pending.email());
        sendCode(userId, pending.email(), VERIFY, pending.passwordHash(), true);
    }

    @Override
    @Transactional
    public TokenResp login(String email, String password, String platform, String appVersion,
                           String remoteAddress) {
        validateDevice(platform, appVersion);
        validatePasswordBytes(password);
        String normalizedEmail = normalizeEmail(email);
        ensureLoginAllowed(normalizedEmail, remoteAddress);

        var credential = emailAuth.findCredential(normalizedEmail);
        String hash = credential == null ? dummyPasswordHash : credential.passwordHash();
        if (!passwords.matches(password, hash) || credential == null) {
            throw failedLogin(normalizedEmail, remoteAddress);
        }

        Instant now = clock.instant();
        UserEntity user = userRepository.lockById(credential.userId());
        if (user == null || !Objects.equals(credential, emailAuth.findCredential(normalizedEmail))) {
            throw failedLogin(normalizedEmail, remoteAddress);
        }
        user = accountStatus.unlockIfExpired(user, now);
        if ("locked".equals(user.status())) {
            throw new ApiException(ErrorCode.ACCOUNT_LOCKED);
        }
        if (!isActive(user)) {
            throw failedLogin(normalizedEmail, remoteAddress);
        }
        ensureLoginAllowed(normalizedEmail, remoteAddress);

        loginAttempts.clearEmail(normalizedEmail);
        UUID deviceId = UUID.randomUUID();
        deviceRepository.insert(new DeviceEntity(deviceId, user.id(), platform, appVersion, now));
        userRepository.updateLastActiveAt(user.id(), now);
        String refreshToken = RefreshTokenCodec.generate();
        refreshTokenRepository.insert(newRefreshToken(user.id(), deviceId, refreshToken, now, jwtProperties.refreshTtl()));
        return issueTokens(new AuthUser(user.id(), user.role(), false), refreshToken);
    }

    private void ensureLoginAllowed(String email, String remoteAddress) {
        if (loginAttempts.isLocked(email, remoteAddress)) {
            throw new ApiException(ErrorCode.TOO_MANY_REQUESTS);
        }
    }

    private ApiException failedLogin(String email, String remoteAddress) {
        return new ApiException(loginAttempts.recordFailure(email, remoteAddress)
                ? ErrorCode.TOO_MANY_REQUESTS : ErrorCode.INVALID_CREDENTIALS);
    }

    @Override
    @Transactional
    public void forgotPassword(String email) {
        String normalizedEmail = normalizeEmail(email);
        var credential = emailAuth.findCredential(normalizedEmail);
        if (credential != null && isActive(userRepository.lockById(credential.userId()))
                && Objects.equals(credential, emailAuth.findCredential(normalizedEmail))) {
            emailAuth.lockEmail(normalizedEmail);
            sendCode(credential.userId(), normalizedEmail, RESET, null, false);
        }
    }

    @Override
    @Transactional(noRollbackFor = InvalidEmailCodeException.class)
    public void resetPassword(String email, String code, String password) {
        validatePasswordBytes(password);
        String normalizedEmail = normalizeEmail(email);
        var credential = emailAuth.findCredential(normalizedEmail);
        if (credential == null || !isActive(userRepository.lockById(credential.userId()))
                || !Objects.equals(credential, emailAuth.findCredential(normalizedEmail))) {
            throw new InvalidEmailCodeException(ErrorCode.CODE_INVALID);
        }

        UUID userId = credential.userId();
        Instant now = clock.instant();
        checkCode(userId, normalizedEmail, RESET, code, now);
        emailAuth.updatePassword(userId, passwords.encode(password), now);
        emailAuth.invalidateCodes(userId, RESET, now);
        emailAuth.invalidateCodes(userId, VERIFY, now);
        refreshTokenRepository.revokeAllForUser(userId, now);
    }

    private void requireGuest(UUID userId) {
        if (!requireActiveUser(userId).guest()) {
            throw new ApiException(ErrorCode.CONFLICT, "Tài khoản đã được nâng cấp");
        }
    }

    private void rejectIfOwned(String email) {
        if (emailAuth.findConfirmedOwner(email) != null) {
            throw new ApiException(ErrorCode.IDENTITY_IN_USE);
        }
    }

    // Callers serialize sends by locking the user row and then the normalized email.
    private void sendCode(UUID userId, String email, String purpose, String passwordHash,
                          boolean rejectIfThrottled) {
        Instant now = clock.instant();
        if (!emailAuth.canSend(userId, email, now.minusSeconds(3600), now.minusSeconds(60))) {
            if (rejectIfThrottled) {
                throw new ApiException(ErrorCode.TOO_MANY_REQUESTS);
            }
            return;
        }

        UUID id = UUID.randomUUID();
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        emailAuth.invalidateCodes(userId, purpose, now);
        emailAuth.insertCode(id, userId, email, purpose, hashEmailCode(id, code), passwordHash,
                now.plus(CODE_TTL), now);
        events.publishEvent(new EmailCodeDelivery.Requested(email, code, purpose));
    }

    private EmailAuthRepository.EmailCode checkCode(UUID userId, String email, String purpose,
                                                      String code, Instant now) {
        var current = emailAuth.findLatestCode(userId, purpose);
        if (current == null || current.usedAt() != null || current.attempts() >= 5
                || (email != null && !current.email().equals(email))) {
            throw new InvalidEmailCodeException(ErrorCode.CODE_INVALID);
        }
        if (!now.isBefore(current.expiresAt())) {
            throw new InvalidEmailCodeException(ErrorCode.CODE_EXPIRED);
        }
        if (!MessageDigest.isEqual(current.codeHash().getBytes(StandardCharsets.US_ASCII),
                hashEmailCode(current.id(), code).getBytes(StandardCharsets.US_ASCII))) {
            emailAuth.failCode(current.id(), now);
            throw new InvalidEmailCodeException(ErrorCode.CODE_INVALID);
        }
        return current;
    }

    // The server secret prevents offline enumeration of six-digit codes from stored hashes.
    private String hashEmailCode(UUID id, String code) {
        return RefreshTokenCodec.hash(jwtProperties.secret() + ":email-code:" + id + ":" + code);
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
            UUID userId, UUID deviceId, String rawToken, Instant now, Duration refreshTtl
    ) {
        return new RefreshTokenEntity(
                UUID.randomUUID(),
                userId,
                deviceId,
                RefreshTokenCodec.hash(rawToken),
                now.plus(refreshTtl),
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

    private static final class InvalidEmailCodeException extends ApiException {

        private InvalidEmailCodeException(ErrorCode code) {
            super(code);
        }
    }

    private static final class ClaimedEmailException extends ApiException {

        private ClaimedEmailException() {
            super(ErrorCode.IDENTITY_IN_USE);
        }
    }

    private static final class ReusedRefreshTokenException extends ApiException {

        private ReusedRefreshTokenException() {
            super(ErrorCode.REFRESH_INVALID);
        }
    }
}