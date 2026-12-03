package vn.hamhoc.auth.google;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

public final class GoogleTokenFixture implements AutoCloseable {

    public static final String AUDIENCE = "google-test-audience";
    private final HttpServer server;
    private volatile RSAKey key;
    private final AtomicInteger requests = new AtomicInteger();

    public GoogleTokenFixture() throws Exception {
        rotate();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/jwks", exchange -> {
            requests.incrementAndGet();
            byte[] body = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.start();
    }

    public URI uri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/jwks");
    }

    public int requests() {
        return requests.get();
    }

    public void rotate() throws Exception {
        key = new RSAKeyGenerator(2048).keyIDFromThumbprint(true).generate();
    }

    public String token(String subject, String email, Consumer<JWTClaimsSet.Builder> changes) throws Exception {
        return token(subject, email, changes, false);
    }

    public String token(String subject, String email, Consumer<JWTClaimsSet.Builder> changes,
                        boolean wrongSignature) throws Exception {
        var claims = new JWTClaimsSet.Builder().issuer("https://accounts.google.com").audience(AUDIENCE)
                .subject(subject).claim("email", email).claim("email_verified", true)
                .claim("name", "Bạn học Google").expirationTime(Date.from(Instant.now().plusSeconds(300)));
        changes.accept(claims);
        RSAKey signingKey = key;
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
                .keyID(signingKey.getKeyID()).build(), claims.build());
        jwt.sign(new RSASSASigner(wrongSignature ? new RSAKeyGenerator(2048).generate() : signingKey));
        return jwt.serialize();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
