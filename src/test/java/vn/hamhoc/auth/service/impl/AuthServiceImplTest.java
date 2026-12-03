package vn.hamhoc.auth.service.impl;

import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.mockito.ArgumentCaptor;
import vn.hamhoc.auth.model.entity.DeviceEntity;
import vn.hamhoc.auth.mail.EmailCodeDelivery;
import vn.hamhoc.auth.model.entity.RefreshTokenEntity;
import vn.hamhoc.auth.model.entity.UserEntity;
import vn.hamhoc.auth.repository.DeviceRepository;
import vn.hamhoc.auth.repository.EmailAuthRepository;
import vn.hamhoc.auth.service.LoginAttemptLimiter;
import vn.hamhoc.auth.service.AccountStatusService;
import vn.hamhoc.auth.repository.RefreshTokenRepository;
import vn.hamhoc.auth.repository.UserRepository;
import vn.hamhoc.common.config.JwtProperties;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;
import vn.hamhoc.common.security.AuthUser;
import vn.hamhoc.common.security.JwtService;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AuthServiceImplTest {

    private static final Instant NOW = Instant.parse("2026-12-02T08:00:00Z");
    private static final Duration REFRESH_TTL = Duration.ofDays(60);
    private static final Duration GUEST_REFRESH_TTL = Duration.ofDays(180);
    private static final String RAW_TOKEN = "old-test-refresh-token";
    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID DEVICE_ID = UUID.randomUUID();
    private static final UUID TOKEN_ID = UUID.randomUUID();

    private final UserRepository users = mock(UserRepository.class);
    private final DeviceRepository devices = mock(DeviceRepository.class);
    private final RefreshTokenRepository tokens = mock(RefreshTokenRepository.class);
    private final JwtService jwt = mock(JwtService.class);
    private final EmailAuthRepository email = mock(EmailAuthRepository.class);
    private final PasswordEncoder passwords = mock(PasswordEncoder.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);

    private final AuthServiceImpl service = new AuthServiceImpl(
            users,
            devices,
            tokens,
            jwt,
            new JwtProperties("a".repeat(32), "ham-hoc", Duration.ofMinutes(15), REFRESH_TTL, GUEST_REFRESH_TTL),
            Clock.fixed(NOW, ZoneOffset.UTC),
            email, mock(LoginAttemptLimiter.class),
            new AccountStatusService(users, tokens, Clock.fixed(NOW, ZoneOffset.UTC)), passwords, events
    );

    @Test
    void createsGuestWithDefaultsAndStoresOnlyTheRefreshTokenHash() {
        when(jwt.issueAccessToken(any(AuthUser.class))).thenReturn("test-access-token");

        var response = service.createGuest(null, "android", "1.0.0");

        UUID userId = response.user().id();
        var device = ArgumentCaptor.forClass(DeviceEntity.class);
        var token = ArgumentCaptor.forClass(RefreshTokenEntity.class);
        var writes = inOrder(users, devices, tokens);

        writes.verify(users).insert(new UserEntity(
                userId, "learner", true, "active", "Asia/Ho_Chi_Minh", NOW));
        writes.verify(devices).insert(device.capture());
        writes.verify(users).insertDefaultSettings(userId);
        writes.verify(users).insertDefaultStats(userId);
        writes.verify(users).insertDefaultWallet(userId, NOW);
        writes.verify(tokens).insert(token.capture());

        assertThat(device.getValue().userId()).isEqualTo(userId);
        assertThat(device.getValue().platform()).isEqualTo("android");
        assertThat(token.getValue().userId()).isEqualTo(userId);
        assertThat(token.getValue().deviceId()).isEqualTo(device.getValue().id());
        assertThat(token.getValue().tokenHash())
                .isEqualTo(RefreshTokenCodec.hash(response.refreshToken()))
                .isNotEqualTo(response.refreshToken());
        assertThat(token.getValue().expiresAt()).isEqualTo(NOW.plus(GUEST_REFRESH_TTL));
        assertThat(response.user().isGuest()).isTrue();
        assertThat(response.accessToken()).isEqualTo("test-access-token");
        assertThat(response.expiresIn()).isEqualTo(900);
    }

    @Test
    void rotatesValidTokenAndUpdatesActivity() {
        stubCurrentToken(NOW.plusSeconds(60), null);

        var user = new UserEntity(
                USER_ID, "learner", true, "active", "Asia/Ho_Chi_Minh", NOW);
        when(users.findById(USER_ID)).thenReturn(user);
        when(tokens.revoke(org.mockito.ArgumentMatchers.eq(TOKEN_ID),
                any(UUID.class), org.mockito.ArgumentMatchers.eq(NOW))).thenReturn(1);
        when(devices.updateLastSeenAt(DEVICE_ID, NOW)).thenReturn(1);
        when(users.updateLastActiveAt(USER_ID, NOW)).thenReturn(1);
        when(jwt.issueAccessToken(new AuthUser(USER_ID, "learner", true)))
                .thenReturn("new-test-access-token");

        var response = service.refresh(RAW_TOKEN);

        var replacement = ArgumentCaptor.forClass(RefreshTokenEntity.class);
        var operations = inOrder(devices, tokens, users);
        String hash = RefreshTokenCodec.hash(RAW_TOKEN);
        operations.verify(users).lockByRefreshTokenHash(hash);
        operations.verify(devices).lockByRefreshTokenHash(hash);
        operations.verify(tokens).findByHashForUpdate(hash);
        operations.verify(users).findById(USER_ID);
        operations.verify(tokens).insert(replacement.capture());
        operations.verify(tokens).revoke(TOKEN_ID, replacement.getValue().id(), NOW);
        operations.verify(devices).updateLastSeenAt(DEVICE_ID, NOW);
        operations.verify(users).updateLastActiveAt(USER_ID, NOW);

        assertThat(response.refreshToken()).isNotBlank().isNotEqualTo(RAW_TOKEN);
        assertThat(replacement.getValue().tokenHash())
                .isEqualTo(RefreshTokenCodec.hash(response.refreshToken()));
        assertThat(response.accessToken()).isEqualTo("new-test-access-token");
        assertThat(response.expiresIn()).isEqualTo(900);
    }

    @Test
    void rejectsTokenAtExpirationWithoutIssuingAnother() {
        stubCurrentToken(NOW, null);

        assertThatThrownBy(() -> service.refresh(RAW_TOKEN))
                .isInstanceOfSatisfying(ApiException.class, exception ->
                        assertThat(exception.errorCode()).isEqualTo(ErrorCode.REFRESH_INVALID));

        verify(tokens, never()).insert(any());
        verify(users, never()).findById(any());
        verifyNoInteractions(jwt);
    }

    @Test
    void revokesActiveTokensForDeviceWhenRevokedTokenIsReused() {
        stubCurrentToken(NOW.plusSeconds(60), NOW.minusSeconds(1));

        assertThatThrownBy(() -> service.refresh(RAW_TOKEN))
                .isInstanceOfSatisfying(ApiException.class, exception ->
                        assertThat(exception.errorCode()).isEqualTo(ErrorCode.REFRESH_INVALID));

        verify(tokens).revokeAllActiveForDevice(DEVICE_ID, NOW);
        verify(tokens, never()).insert(any());
        verify(users, never()).findById(any());
        verifyNoInteractions(jwt);
    }

    @Test
    void stagesHashedCodeAndPasswordOnlyWhenSendLimitsAllow() {
        String address = "learner@example.com";
        when(users.lockById(USER_ID)).thenReturn(new UserEntity(
                USER_ID, "learner", true, "active", "UTC", NOW));
        when(passwords.encode("strong-password")).thenReturn("bcrypt-hash");
        when(email.canSend(USER_ID, address, NOW.minusSeconds(3600), NOW.minusSeconds(60)))
                .thenReturn(false, true);
        assertThatThrownBy(() -> service.upgradeEmail(USER_ID, address, "strong-password"))
                .isInstanceOfSatisfying(ApiException.class, exception ->
                        assertThat(exception.errorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS));
        verifyNoInteractions(events);

        service.upgradeEmail(USER_ID, address, "strong-password");
        var requested = ArgumentCaptor.forClass(EmailCodeDelivery.Requested.class);
        verify(events).publishEvent(requested.capture());
        assertThat(requested.getValue().code()).matches("[0-9]{6}");
        var id = ArgumentCaptor.forClass(UUID.class);
        var hash = ArgumentCaptor.forClass(String.class);
        verify(email).insertCode(id.capture(), org.mockito.ArgumentMatchers.eq(USER_ID),
                org.mockito.ArgumentMatchers.eq(address), org.mockito.ArgumentMatchers.eq("verify_email"),
                hash.capture(), org.mockito.ArgumentMatchers.eq("bcrypt-hash"),
                org.mockito.ArgumentMatchers.eq(NOW.plusSeconds(600)), org.mockito.ArgumentMatchers.eq(NOW));
        assertThat(hash.getValue()).isEqualTo(RefreshTokenCodec.hash(
                "a".repeat(32) + ":email-code:" + id.getValue() + ":" + requested.getValue().code()));
    }

    @Test
    void reportsIncorrectExpiredAndUsedCodesSeparately() {
        String address = "learner@example.com";
        var id = UUID.randomUUID();
        String hash = RefreshTokenCodec.hash("a".repeat(32) + ":email-code:" + id + ":012345");
        when(users.lockById(USER_ID)).thenReturn(new UserEntity(
                USER_ID, "learner", true, "active", "UTC", NOW));
        when(email.findLatestCode(USER_ID, "verify_email")).thenReturn(
                new EmailAuthRepository.EmailCode(id, address, hash, "bcrypt", 4, NOW.plusSeconds(60), null),
                new EmailAuthRepository.EmailCode(id, address, hash, "bcrypt", 5, NOW.plusSeconds(60), NOW),
                new EmailAuthRepository.EmailCode(id, address, hash, "bcrypt", 0, NOW, null));
        for (var expected : new ErrorCode[]{ErrorCode.CODE_INVALID, ErrorCode.CODE_INVALID, ErrorCode.CODE_EXPIRED}) {
            assertThatThrownBy(() -> service.verifyUpgradeEmail(USER_ID, "654321"))
                    .isInstanceOfSatisfying(ApiException.class, exception ->
                            assertThat(exception.errorCode()).isEqualTo(expected));
        }
        verify(email).failCode(id, NOW);
        verify(email, never()).insertIdentity(any(), any(), any(), any());
    }

    @Test
    void verifiesCorrectCodeAndCreatesIdentityOnlyAfterConfirmation() {
        String address = "learner@example.com";
        UUID id = UUID.randomUUID();
        String code = "012345";
        String hash = RefreshTokenCodec.hash("a".repeat(32) + ":email-code:" + id + ":" + code);
        when(users.lockById(USER_ID)).thenReturn(new UserEntity(
                USER_ID, "learner", true, "active", "UTC", NOW));
        when(email.findLatestCode(USER_ID, "verify_email")).thenReturn(
                new EmailAuthRepository.EmailCode(id, address, hash, "bcrypt", 0, NOW.plusSeconds(60), null));

        service.verifyUpgradeEmail(USER_ID, code);

        var writes = inOrder(email);
        writes.verify(email).verifyEmail(USER_ID, address, "bcrypt", NOW);
        writes.verify(email).insertIdentity(any(UUID.class), org.mockito.ArgumentMatchers.eq(USER_ID),
                org.mockito.ArgumentMatchers.eq(address), org.mockito.ArgumentMatchers.eq(NOW));
        writes.verify(email).invalidateCodes(USER_ID, "verify_email", NOW);
    }

    private void stubCurrentToken(Instant expiresAt, Instant revokedAt) {
        String hash = RefreshTokenCodec.hash(RAW_TOKEN);
        when(users.lockByRefreshTokenHash(hash)).thenReturn(USER_ID);
        when(devices.lockByRefreshTokenHash(hash)).thenReturn(DEVICE_ID);
        when(tokens.findByHashForUpdate(hash)).thenReturn(new RefreshTokenEntity(
                TOKEN_ID, USER_ID, DEVICE_ID, hash, expiresAt,
                revokedAt, null, NOW.minusSeconds(120)));
    }
}
