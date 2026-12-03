package vn.hamhoc.auth.service.impl;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import vn.hamhoc.auth.google.GoogleIdTokenVerifier;
import vn.hamhoc.auth.google.GoogleIdentityRepository;
import vn.hamhoc.auth.model.entity.DeviceEntity;
import vn.hamhoc.auth.model.entity.RefreshTokenEntity;
import vn.hamhoc.auth.model.resp.TokenResp;
import vn.hamhoc.auth.repository.DeviceRepository;
import vn.hamhoc.auth.repository.EmailAuthRepository;
import vn.hamhoc.auth.repository.RefreshTokenRepository;
import vn.hamhoc.auth.repository.UserRepository;
import vn.hamhoc.auth.service.AccountStatusService;
import vn.hamhoc.auth.service.LoginAttemptLimiter;
import vn.hamhoc.common.config.JwtProperties;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;
import vn.hamhoc.common.security.AuthUser;
import vn.hamhoc.common.security.JwtService;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

@Service
public class GoogleAuthService {

    private final GoogleIdTokenVerifier verifier;
    private final GoogleIdentityRepository identities;
    private final EmailAuthRepository emails;
    private final UserRepository users;
    private final DeviceRepository devices;
    private final RefreshTokenRepository tokens;
    private final AccountStatusService statuses;
    private final LoginAttemptLimiter limiter;
    private final JwtService jwt;
    private final JwtProperties jwtProperties;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final ApplicationEventPublisher events;

    public GoogleAuthService(GoogleIdTokenVerifier verifier, GoogleIdentityRepository identities,
                             EmailAuthRepository emails, UserRepository users, DeviceRepository devices,
                             RefreshTokenRepository tokens, AccountStatusService statuses,
                             LoginAttemptLimiter limiter, JwtService jwt, JwtProperties jwtProperties,
                             Clock clock, TransactionTemplate transaction, ApplicationEventPublisher events) {
        this.verifier = verifier;
        this.identities = identities;
        this.emails = emails;
        this.users = users;
        this.devices = devices;
        this.tokens = tokens;
        this.statuses = statuses;
        this.limiter = limiter;
        this.jwt = jwt;
        this.jwtProperties = jwtProperties;
        this.clock = clock;
        this.transaction = transaction;
        this.events = events;
    }

    public void upgrade(UUID userId, String idToken, String ip) {
        var identity = verify(idToken, ip);
        try {
            transaction.executeWithoutResult(status -> {
                var user = users.lockById(userId);
                if (user == null || !"active".equals(user.status())) {
                    throw new ApiException(ErrorCode.UNAUTHORIZED);
                }
                if (!user.guest()) {
                    throw new ApiException(ErrorCode.CONFLICT, "Tài khoản đã được nâng cấp");
                }
                rejectOtherOwner(identities.findOwner(identity.subject()), userId);
                emails.lockEmail(identity.email());
                rejectOtherOwner(emails.findConfirmedOwner(identity.email()), userId);
                var now = clock.instant();
                String name = identity.name() == null ? null : identity.name().replace("\0", "").strip();
                identities.upgrade(userId, identity.email(), name == null || name.isEmpty() ? null : name, now);
                identities.insert(UUID.randomUUID(), userId, identity.subject(), identity.email(), now);
                events.publishEvent(new GoogleGuestUpgraded(userId));
            });
        } catch (DuplicateKeyException e) {
            throw identityInUse();
        }
    }

    public TokenResp login(String idToken, String ip, String platform, String appVersion) {
        var identity = verify(idToken, ip);
        if (!"android".equals(platform) && !"ios".equals(platform)) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Nền tảng ứng dụng phải là android hoặc ios");
        }
        if (appVersion != null && appVersion.length() > 20) {
            throw new ApiException(ErrorCode.VALIDATION_FAILED, "Phiên bản ứng dụng không được dài quá 20 ký tự");
        }

        try {
            return transaction.execute(status -> createSession(identity, platform, appVersion));
        } catch (DuplicateKeyException e) {
            throw identityInUse();
        }
    }

    private TokenResp createSession(GoogleIdTokenVerifier.Identity identity, String platform, String appVersion) {
        UUID owner = identities.findOwner(identity.subject());
        UUID userId = owner == null ? emails.findConfirmedOwner(identity.email()) : owner;
        if (userId == null) {
            throw new ApiException(ErrorCode.NOT_FOUND);
        }

        var user = users.lockById(userId);
        if (user == null || "deleted".equals(user.status()) || user.guest()) {
            throw new ApiException(ErrorCode.UNAUTHORIZED);
        }

        UUID currentOwner = identities.findOwner(identity.subject());
        rejectOtherOwner(currentOwner, userId);
        if (currentOwner == null && (owner != null
                || !Objects.equals(userId, emails.findConfirmedOwner(identity.email())))) {
            throw new ApiException(ErrorCode.UNAUTHORIZED);
        }

        var now = clock.instant();
        user = statuses.unlockIfExpired(user, now);
        if ("locked".equals(user.status())) {
            throw new ApiException(ErrorCode.ACCOUNT_LOCKED);
        }
        if (!"active".equals(user.status())) {
            throw new ApiException(ErrorCode.UNAUTHORIZED);
        }
        if (currentOwner == null) {
            if (!identity.workspace() && !identity.email().endsWith("@gmail.com")
                    && !identity.email().endsWith("@googlemail.com")) {
                throw new ApiException(ErrorCode.IDENTITY_IN_USE,
                        "Vui lòng đăng nhập bằng email rồi liên kết Google trong Cài đặt");
            }
            identities.insert(UUID.randomUUID(), userId, identity.subject(), identity.email(), now);
        }

        UUID deviceId = UUID.randomUUID();
        devices.insert(new DeviceEntity(deviceId, userId, platform, appVersion, now));
        users.updateLastActiveAt(userId, now);
        String refresh = RefreshTokenCodec.generate();
        tokens.insert(new RefreshTokenEntity(UUID.randomUUID(), userId, deviceId,
                RefreshTokenCodec.hash(refresh), now.plus(jwtProperties.refreshTtl()), null, null, now));
        return new TokenResp(jwt.issueAccessToken(new AuthUser(userId, user.role(), false)),
                refresh, jwtProperties.accessTtl().toSeconds());
    }

    private GoogleIdTokenVerifier.Identity verify(String token, String ip) {
        if (limiter.isIpLocked(ip)) {
            throw new ApiException(ErrorCode.TOO_MANY_REQUESTS);
        }
        try {
            return verifier.verify(token);
        } catch (ApiException e) {
            if (e.errorCode() == ErrorCode.UNAUTHORIZED && limiter.recordIpFailure(ip)) {
                throw new ApiException(ErrorCode.TOO_MANY_REQUESTS);
            }
            throw e;
        }
    }

    private static void rejectOtherOwner(UUID owner, UUID userId) {
        if (owner != null && !owner.equals(userId)) {
            throw identityInUse();
        }
    }

    private static ApiException identityInUse() {
        return new ApiException(ErrorCode.IDENTITY_IN_USE, "Tài khoản Google đã được dùng");
    }

    public record GoogleGuestUpgraded(UUID userId) {}
}
