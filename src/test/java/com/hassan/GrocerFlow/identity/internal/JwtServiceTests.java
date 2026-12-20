package com.hassan.GrocerFlow.identity.internal;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTests {

    private static final String SECRET = "unit-test-grocerflow-jwt-secret-key-at-least-32-bytes";
    private static final String OTHER_SECRET = "different-grocerflow-jwt-secret-key-at-least-32-bytes";
    private static final String ISSUER = "grocerflow-test";

    @Test
    void issueAndDecodeToken_containsExpectedClaims() {
        SecretKey key = secretKey(SECRET);
        JwtProperties props = new JwtProperties(SECRET, ISSUER, Duration.ofMinutes(30));
        JwtEncoder encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        JwtDecoder decoder = jwtDecoder(key, ISSUER);

        JwtService jwtService = new JwtService(encoder, props);
        User user = User.createCustomer("user@example.com", "shopper", "hashed", "Shopper Name");
        ReflectionTestUtils.setField(user, "id", 42L);

        JwtService.IssuedToken issued = jwtService.issueToken(user);
        Jwt decoded = decoder.decode(issued.accessToken());

        assertThat(issued.expiresInSeconds()).isEqualTo(1800L);
        assertThat(decoded.getSubject()).isEqualTo("42");
        assertThat(decoded.getClaimAsString("username")).isEqualTo("shopper");
        assertThat(decoded.getClaimAsString("email")).isEqualTo("user@example.com");
        assertThat(decoded.getClaimAsString("role")).isEqualTo("CUSTOMER");
        assertThat(decoded.getClaimAsString("iss")).isEqualTo(ISSUER);
        assertThat(decoded.getId()).isNotBlank();
    }

    @Test
    void decodeToken_rejectsWrongSecretAndExpiredToken() {
        SecretKey key = secretKey(SECRET);
        JwtEncoder encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));

        Instant issuedAt = Instant.now().minusSeconds(300);
        Instant expiresAt = Instant.now().minusSeconds(120);
        JwtClaimsSet expiredClaims = JwtClaimsSet.builder()
            .issuer(ISSUER)
            .subject("7")
            .id(UUID.randomUUID().toString())
            .issuedAt(issuedAt)
            .expiresAt(expiresAt)
            .claim("username", "shopper")
            .claim("email", "user@example.com")
            .claim("role", "CUSTOMER")
            .build();
        String expiredToken = encoder.encode(
            JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), expiredClaims)
        ).getTokenValue();

        JwtService jwtService = new JwtService(encoder, new JwtProperties(SECRET, ISSUER, Duration.ofMinutes(30)));
        User user = User.createCustomer("user@example.com", "shopper", "hashed", "Shopper Name");
        ReflectionTestUtils.setField(user, "id", 7L);
        String validToken = jwtService.issueToken(user).accessToken();

        JwtDecoder validDecoder = jwtDecoder(key, ISSUER);
        JwtDecoder wrongSecretDecoder = jwtDecoder(secretKey(OTHER_SECRET), ISSUER);

        assertThatThrownBy(() -> validDecoder.decode(expiredToken))
            .isInstanceOf(JwtValidationException.class);
        assertThatThrownBy(() -> wrongSecretDecoder.decode(validToken))
            .isInstanceOf(JwtException.class);
    }

    @Test
    void devSeedBcryptHashes_matchDocumentedPasswords() {
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        assertThat(encoder.matches("Password123!", "$2a$10$0Hzoq0TEdh9CWci6E3H/2.r8B.0.IckLbl/H7FFQRr4WYlg9eC/z.")).isTrue();
        assertThat(encoder.matches("AdminPass123!", "$2a$10$2O7pZzHfIaS578eOrjenjuzqvnF7f200wKxobKeIzKu3iBOfJyAUi")).isTrue();
    }

    private SecretKey secretKey(String secret) {
        return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }

    private JwtDecoder jwtDecoder(SecretKey key, String issuer) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key)
            .macAlgorithm(MacAlgorithm.HS256)
            .build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(issuer));
        return decoder;
    }
}
