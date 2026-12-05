package ca.fleetops.testsupport;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/**
 * A stand-in identity provider for tests only (ADR-0005 decision 7). It makes its own RSA key, serves the
 * public key on a local JWKS endpoint, and signs tokens the way Auth0 does with the RFC 9068 profile.
 * The API validates them with exactly the production code; no live Auth0 account is ever used in CI.
 * This class exists only in test sources.
 */
public final class TestIssuer {

    public static final String ISSUER = "https://issuer.fleetops.test/";
    public static final String AUDIENCE = "https://api.fleetops.test";

    private final RSAKey key;
    private final RSAKey otherKey;
    private final HttpServer server;
    private final AtomicBoolean down = new AtomicBoolean();
    private final Map<String, String> userInfo = new ConcurrentHashMap<>();

    public TestIssuer() {
        try {
            key = new RSAKeyGenerator(2048).keyID("test-key-1").generate();
            otherKey = new RSAKeyGenerator(2048).keyID("unknown-key").generate();
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (JOSEException | IOException e) {
            throw new IllegalStateException(e);
        }
        byte[] jwks = new JWKSet(key.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
        server.createContext("/.well-known/jwks.json", exchange -> {
            if (down.get()) {
                exchange.sendResponseHeaders(503, -1);
            } else {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, jwks.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(jwks);
                }
            }
            exchange.close();
        });
        // OpenID Connect userinfo (ID-3a): answers for the subject of the presented access token, like Auth0.
        server.createContext("/userinfo", exchange -> {
            String json = userInfoFor(exchange);
            if (json == null) {
                exchange.sendResponseHeaders(401, -1);
            } else {
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
            exchange.close();
        });
        server.start();
    }

    public String userInfoUri() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/userinfo";
    }

    /** What {@code /userinfo} returns for {@code subject}: its email and whether it is verified. Synthetic. */
    public void setUserInfo(String subject, String email, boolean verified) {
        userInfo.put(subject, "{\"sub\":\"" + subject + "\",\"email\":\"" + email + "\",\"email_verified\":" + verified
                + ",\"name\":\"Synthetic Invitee\"}");
    }

    private String userInfoFor(HttpExchange exchange) {
        String header = exchange.getRequestHeaders().getFirst("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            return null;
        }
        try {
            SignedJWT jwt = SignedJWT.parse(header.substring(7));
            if (!jwt.verify(new com.nimbusds.jose.crypto.RSASSAVerifier(key.toRSAPublicKey()))) {
                return null;
            }
            return userInfo.get(jwt.getJWTClaimsSet().getSubject());
        } catch (java.text.ParseException | JOSEException e) {
            return null;
        }
    }

    public String jwkSetUri() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/.well-known/jwks.json";
    }

    /** Simulates an identity-provider outage: the key endpoint answers 503. */
    public void setDown(boolean value) {
        down.set(value);
    }

    /** A valid access token for {@code subject}; {@code changes} adjusts claims for negative tests. */
    public String accessToken(String subject, Consumer<JWTClaimsSet.Builder> changes) {
        return sign(key, new JOSEObjectType("at+jwt"), claims(subject, changes));
    }

    public String accessToken(String subject) {
        return accessToken(subject, c -> { });
    }

    /** Same claims, signed by a key the issuer never published (forged, or rotated and unknown). */
    public String tokenFromUnknownKey(String subject) {
        return sign(otherKey, new JOSEObjectType("at+jwt"), claims(subject, c -> { }));
    }

    /** An OIDC ID token: typ JWT and audience = the web application, not the API. */
    public String idToken(String subject) {
        return sign(key, JOSEObjectType.JWT, claims(subject, c -> c.audience("web-client-id")));
    }

    /** Correct claims and audience but typ JWT, to test the token-type check on its own. */
    public String tokenWithTypeJwt(String subject) {
        return sign(key, JOSEObjectType.JWT, claims(subject, c -> { }));
    }

    /** Signed with HS256 (a shared secret) instead of RS256. */
    public String hs256Token(String subject) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).type(new JOSEObjectType("at+jwt"))
                    .keyID(key.getKeyID()).build(), claims(subject, c -> { }));
            jwt.sign(new MACSigner(UUID.randomUUID().toString() + UUID.randomUUID()));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private JWTClaimsSet claims(String subject, Consumer<JWTClaimsSet.Builder> changes) {
        Instant now = Instant.now();
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject(subject)
                .audience(List.of(AUDIENCE))
                .issueTime(Date.from(now))
                .notBeforeTime(Date.from(now.minusSeconds(5)))
                .expirationTime(Date.from(now.plusSeconds(900)))
                .jwtID(UUID.randomUUID().toString())
                .claim("client_id", "web-client-id")
                .claim("scope", "openid profile email");
        changes.accept(builder);
        return builder.build();
    }

    private static String sign(RSAKey signingKey, JOSEObjectType type, JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).type(type)
                    .keyID(signingKey.getKeyID()).build(), claims);
            jwt.sign(new RSASSASigner(signingKey));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }
}
