package vn.hamhoc.auth.google;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.proc.BadJWTException;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import vn.hamhoc.common.error.ApiException;
import vn.hamhoc.common.error.ErrorCode;

import java.net.URI;
import java.text.ParseException;
import java.time.Clock;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Component
public class GoogleIdTokenVerifier {

    private static final Set<String> ISSUERS = Set.of("accounts.google.com", "https://accounts.google.com");
    private final DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();

    public GoogleIdTokenVerifier(@Value("${hamhoc.google.client-ids}") String clientIds,
                                 @Value("${hamhoc.google.jwks-uri}") URI jwksUri,
                                 Clock clock) throws java.net.MalformedURLException {
        Set<String> audiences = Arrays.stream(clientIds.split(","))
                .map(String::strip).filter(id -> !id.isEmpty()).collect(Collectors.toUnmodifiableSet());
        if (audiences.isEmpty()) {
            throw new IllegalArgumentException("Google client ID allowlist must not be empty");
        }
        var keys = JWKSourceBuilder.<SecurityContext>create(jwksUri.toURL())
                .refreshAheadCache(false)
                .rateLimited(1000)
                .build();
        processor.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, keys));
        processor.setJWTClaimsSetVerifier((claims, context) -> {
            try {
                String issuer = claims.getIssuer();
                if (issuer == null || !ISSUERS.contains(issuer)
                        || claims.getAudience().stream().noneMatch(audiences::contains)
                        || claims.getExpirationTime() == null
                        || !clock.instant().isBefore(claims.getExpirationTime().toInstant())
                        || (claims.getNotBeforeTime() != null
                            && clock.instant().isBefore(claims.getNotBeforeTime().toInstant()))
                        || !Boolean.TRUE.equals(claims.getBooleanClaim("email_verified"))
                        || !validValue(claims.getSubject())
                        || !validValue(claims.getStringClaim("email"))) {
                    throw new BadJWTException("Invalid Google claims");
                }
            } catch (ParseException e) {
                throw new BadJWTException("Invalid Google claims");
            }
        });
    }

    public Identity verify(String token) {
        if (token == null || token.isBlank() || token.length() > 16384) {
            throw new ApiException(ErrorCode.UNAUTHORIZED);
        }
        try {
            var claims = processor.process(token, null);
            return new Identity(claims.getSubject(), claims.getStringClaim("email").toLowerCase(Locale.ROOT),
                    claims.getClaim("name") instanceof String name ? name : null,
                    claims.getClaim("hd") instanceof String domain && !domain.isBlank());
        } catch (ParseException | com.nimbusds.jose.proc.BadJOSEException | JOSEException e) {
            throw new ApiException(ErrorCode.UNAUTHORIZED);
        }
    }

    private static boolean validValue(String value) {
        return value != null && !value.isBlank() && value.length() <= 255 && value.indexOf(0) < 0;
    }

    public record Identity(String subject, String email, String name, boolean workspace) {}
}
