package ca.fleetops.platform.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * Turns every failure to verify a token, including the identity provider's keys being unreachable,
 * into "invalid token" (401). Nothing fails open and nothing becomes a 500 (ADR-0005 decision 8).
 * Tokens are never logged.
 */
final class FailClosedJwtDecoder implements JwtDecoder {

    private static final Logger log = LoggerFactory.getLogger(FailClosedJwtDecoder.class);

    private final JwtDecoder delegate;

    FailClosedJwtDecoder(JwtDecoder delegate) {
        this.delegate = delegate;
    }

    /** Refuses every token: used when sign-in isn't configured (local or test without an issuer). */
    static JwtDecoder refuseAll() {
        return token -> {
            throw new BadJwtException("Sign-in is not configured");
        };
    }

    @Override
    public Jwt decode(String token) throws JwtException {
        try {
            return delegate.decode(token);
        } catch (BadJwtException e) {
            throw e;
        } catch (JwtException | IllegalStateException e) {
            log.warn("Access token could not be verified (identity provider keys unavailable?): {}", e.getClass().getSimpleName());
            throw new BadJwtException("The token could not be verified", e);
        }
    }
}
