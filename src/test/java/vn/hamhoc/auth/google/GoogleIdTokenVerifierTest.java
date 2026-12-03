package vn.hamhoc.auth.google;

import org.junit.jupiter.api.Test;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;

import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GoogleIdTokenVerifierTest {

    @Test
    void verifiesClaimsAndRefreshesTheCachedKeysOnRotation() throws Exception {
        try (var google = new GoogleTokenFixture()) {
            var verifier = new GoogleIdTokenVerifier("another-client, " + GoogleTokenFixture.AUDIENCE,
                    google.uri(), Clock.systemUTC());
            var token = google.token("sub", "A@example.com", claims -> claims.issuer("accounts.google.com"));
            assertThat(verifier.verify(token).email()).isEqualTo("a@example.com");
            assertThat(verifier.verify(token).subject()).isEqualTo("sub");
            assertThat(google.requests()).isEqualTo(1);
            google.rotate();
            // Nimbus throttles outbound refreshes to protect against a burst of unknown key IDs.
            Thread.sleep(1100);
            assertThat(verifier.verify(google.token("new-sub", "a@example.com", claims -> {})).subject())
                    .isEqualTo("new-sub");
            assertThat(google.requests()).isEqualTo(2);
        }
    }

    @Test
    void rejectsInvalidSignaturesAndRequiredClaimsWithTheSameError() throws Exception {
        try (var google = new GoogleTokenFixture()) {
            var verifier = new GoogleIdTokenVerifier(GoogleTokenFixture.AUDIENCE, google.uri(), Clock.systemUTC());
            for (String token : List.of(
                    google.token("sub", "a@example.com", claims -> {}, true),
                    google.token("sub", "a@example.com", claims -> claims.expirationTime(Date.from(Instant.now()))),
                    google.token("sub", "a@example.com", claims -> claims.audience("wrong")),
                    google.token("sub", "a@example.com", claims -> claims.issuer("other")),
                    google.token("sub", "a@example.com", claims -> claims.claim("email_verified", false)),
                    google.token(null, "a@example.com", claims -> {}),
                    google.token("sub", null, claims -> {}))) {
                assertThatThrownBy(() -> verifier.verify(token))
                        .isInstanceOfSatisfying(ApiException.class,
                                error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.UNAUTHORIZED));
            }
        }
    }
}
