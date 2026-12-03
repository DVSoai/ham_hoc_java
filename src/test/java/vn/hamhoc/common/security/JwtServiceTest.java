package vn.hamhoc.common.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import vn.hamhoc.common.config.JwtProperties;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class JwtServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-02T08:00:00Z");
    private static final Duration ACCESS_TTL = Duration.ofMinutes(15);
    private static final String TEST_KEY = "a".repeat(32);
    private static final AuthUser USER = new AuthUser(UUID.randomUUID(), "learner", true);

    private final JwtService issuer = service(TEST_KEY, "ham-hoc", NOW);

    @Test
    void issuesAndReadsAnAccessToken() throws Exception {
        String token = issuer.issueAccessToken(USER);
        SignedJWT jwt = SignedJWT.parse(token);
        var claims = jwt.getJWTClaimsSet();

        assertThat(jwt.getHeader().getAlgorithm()).isEqualTo(JWSAlgorithm.HS256);
        assertThat(claims.getIssuer()).isEqualTo("ham-hoc");
        assertThat(claims.getIssueTime().toInstant()).isEqualTo(NOW);
        assertThat(claims.getExpirationTime().toInstant()).isEqualTo(NOW.plus(ACCESS_TTL));
        assertThat(claims.getJWTID()).isNotBlank();
        assertThat(issuer.readAccessToken(token)).contains(USER);
    }

    @Test
    void rejectsTokenAtItsExpirationTime() {
        JwtService reader = service(TEST_KEY, "ham-hoc", NOW.plus(ACCESS_TTL));

        assertThat(reader.readAccessToken(issuer.issueAccessToken(USER))).isEmpty();
    }

    @Test
    void rejectsTokenSignedWithAnotherKey() {
        JwtService reader = service("b".repeat(32), "ham-hoc", NOW);

        assertThat(reader.readAccessToken(issuer.issueAccessToken(USER))).isEmpty();
    }

    @Test
    void rejectsTokenFromAnotherIssuerWithTheSameKey() {
        JwtService reader = service(TEST_KEY, "other-app", NOW);

        assertThat(reader.readAccessToken(issuer.issueAccessToken(USER))).isEmpty();
    }

    private static JwtService service(String key, String issuer, Instant now) {
        var properties = new JwtProperties(key, issuer, ACCESS_TTL, Duration.ofDays(60), Duration.ofDays(180));
        return new JwtService(properties, Clock.fixed(now, ZoneOffset.UTC));
    }
}