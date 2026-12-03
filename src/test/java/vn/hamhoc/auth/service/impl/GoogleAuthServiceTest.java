package vn.hamhoc.auth.service.impl;

import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionTemplate;
import vn.hamhoc.auth.google.GoogleIdTokenVerifier;
import vn.hamhoc.auth.google.GoogleIdentityRepository;
import vn.hamhoc.auth.repository.DeviceRepository;
import vn.hamhoc.auth.repository.EmailAuthRepository;
import vn.hamhoc.auth.repository.RefreshTokenRepository;
import vn.hamhoc.auth.repository.UserRepository;
import vn.hamhoc.auth.service.AccountStatusService;
import vn.hamhoc.auth.service.LoginAttemptLimiter;
import vn.hamhoc.common.config.JwtProperties;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;
import vn.hamhoc.common.security.JwtService;

import java.time.Clock;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GoogleAuthServiceTest {

    private static final String IP = "192.0.2.200";
    private final GoogleIdTokenVerifier verifier = mock(GoogleIdTokenVerifier.class);
    private final LoginAttemptLimiter limiter = mock(LoginAttemptLimiter.class);
    private final TransactionTemplate transaction = mock(TransactionTemplate.class);
    private final GoogleAuthService service = new GoogleAuthService(verifier, mock(GoogleIdentityRepository.class),
            mock(EmailAuthRepository.class), mock(UserRepository.class), mock(DeviceRepository.class),
            mock(RefreshTokenRepository.class), mock(AccountStatusService.class), limiter, mock(JwtService.class),
            mock(JwtProperties.class), Clock.systemUTC(), transaction, mock(ApplicationEventPublisher.class));

    @Test
    void invalidGoogleTokensUseTheIpLimitBeforeOpeningATransaction() {
        when(verifier.verify("bad")).thenThrow(new ApiException(ErrorCode.UNAUTHORIZED));
        when(limiter.recordIpFailure(IP)).thenReturn(false, true);
        assertThatThrownBy(() -> service.login("bad", IP, "android", null))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
        assertThatThrownBy(() -> service.upgrade(UUID.randomUUID(), "bad", IP))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS));
        verifyNoInteractions(transaction);
    }

    @Test
    void lockedIpDoesNotReachTheVerifier() {
        when(limiter.isIpLocked(IP)).thenReturn(true);
        assertThatThrownBy(() -> service.login("any", IP, "android", null))
                .isInstanceOfSatisfying(ApiException.class,
                        error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.TOO_MANY_REQUESTS));
        verifyNoInteractions(verifier, transaction);
    }
}
