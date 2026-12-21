package com.logapriya.redirectx.auth;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Component;

import com.logapriya.redirectx.common.AppProperties;
import com.nimbusds.jose.jwk.source.ImmutableSecret;

/**
 * Issues and verifies HS256 JWTs. The subject is the numeric user id; the server never trusts
 * a client-supplied owner id, it always reads the id from the verified token.
 */
@Component
public class JwtService {

    private static final Logger log = LoggerFactory.getLogger(JwtService.class);
    static final String ISSUER = "redirectx";

    private final SecretKey key;
    private final AppProperties props;
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;

    public JwtService(AppProperties props) {
        this.props = props;
        this.key = new SecretKeySpec(resolveSecret(props.security().jwtSecret()), "HmacSHA256");
        this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        this.decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
    }

    private static byte[] resolveSecret(String configured) {
        if (configured == null || configured.isBlank()) {
            // Dev convenience only: tokens become invalid on restart. Production must set JWT_SECRET.
            log.warn("JWT_SECRET is not set; using an ephemeral random key (tokens will not survive restart)");
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            return random;
        }
        byte[] bytes = configured.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalStateException("JWT_SECRET must be at least 32 bytes for HS256");
        }
        return bytes;
    }

    public JwtDecoder decoder() { return decoder; }

    public record IssuedToken(String value, Instant expiresAt) {}

    public IssuedToken issue(User user) {
        Instant now = Instant.now();
        Instant exp = now.plus(props.security().jwtTtl());
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(ISSUER)
                .subject(String.valueOf(user.getId()))
                .issuedAt(now)
                .expiresAt(exp)
                .claim("email", user.getEmail())
                // Role is read at login; a promotion takes effect on the next login (token TTL bounds the delay)
                .claim("roles", java.util.List.of(user.getRole()))
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedToken(token, exp);
    }

}
