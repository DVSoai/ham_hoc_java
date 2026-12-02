package vn.hamhoc.common.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.stereotype.Service;
import vn.hamhoc.common.config.JwtProperties;

import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class JwtService {

    private static final Set<String> ROLES = Set.of("learner", "editor", "admin");

    private final JwtProperties properties;
    private final Clock clock;
    private final MACSigner signer;
    private final MACVerifier verifier;

    public JwtService(JwtProperties properties, Clock clock) {
        this.properties = properties;
        this.clock = clock;

        byte[] key = properties.secret().getBytes(StandardCharsets.UTF_8);
        try {
            this.signer = new MACSigner(key);
            this.verifier = new MACVerifier(key);
        } catch (JOSEException exception) {
            throw new IllegalStateException("Could not initialize JWT signing", exception);
        }
    }

    public String issueAccessToken(AuthUser user) {
        Instant now = clock.instant();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(user.userId().toString())
                .claim("role", user.role())
                .claim("guest", user.guest())
                .issuer(properties.issuer())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plus(properties.accessTtl())))
                .jwtID(UUID.randomUUID().toString())
                .build();

        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
        try {
            jwt.sign(signer);
            return jwt.serialize();
        } catch (JOSEException exception) {
            throw new IllegalStateException("Could not sign access token", exception);
        }
    }

    public Optional<AuthUser> readAccessToken(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }

        try {
            SignedJWT jwt = SignedJWT.parse(token);
            if (!JWSAlgorithm.HS256.equals(jwt.getHeader().getAlgorithm())
                    || !jwt.verify(verifier)) {
                return Optional.empty();
            }

            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date expiration = claims.getExpirationTime();
            if (!properties.issuer().equals(claims.getIssuer())
                    || expiration == null
                    || !clock.instant().isBefore(expiration.toInstant())) {
                return Optional.empty();
            }

            String subject = claims.getSubject();
            String role = claims.getStringClaim("role");
            Boolean guest = claims.getBooleanClaim("guest");
            if (subject == null || role == null || !ROLES.contains(role) || guest == null) {
                return Optional.empty();
            }

            return Optional.of(new AuthUser(UUID.fromString(subject), role, guest));
        } catch (ParseException | JOSEException | IllegalArgumentException exception) {
            return Optional.empty();
        }
    }
}