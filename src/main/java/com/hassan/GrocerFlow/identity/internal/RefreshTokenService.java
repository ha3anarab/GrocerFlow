package com.hassan.GrocerFlow.identity.internal;

import com.hassan.GrocerFlow.identity.internal.InvalidRefreshTokenException.Reason;
import com.hassan.GrocerFlow.shared.UnauthorizedException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.*;

@Slf4j
@Service
class RefreshTokenService {

    private static final int TOKEN_BYTES = 32;
    private static final String INVALID_TOKEN_MESSAGE = "Invalid or expired refresh token";
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64_URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final HexFormat HEX_FORMAT = HexFormat.of();

    private final RefreshTokenRepository refreshTokenRepository;
    private final UserRepository userRepository;
    private final RefreshTokenProperties properties;
    private final Clock clock;

    @Autowired
    RefreshTokenService(
        RefreshTokenRepository refreshTokenRepository,
        UserRepository userRepository,
        RefreshTokenProperties properties
    ) {
        this(refreshTokenRepository, userRepository, properties, Clock.systemUTC());
    }

    RefreshTokenService(
        RefreshTokenRepository refreshTokenRepository,
        UserRepository userRepository,
        RefreshTokenProperties properties,
        Clock clock
    ) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.userRepository = userRepository;
        this.properties = properties;
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    static String sha256Hex(String rawToken) {
        Objects.requireNonNull(rawToken, "rawToken must not be null");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(rawToken.getBytes(StandardCharsets.UTF_8));
            return HEX_FORMAT.formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm not available", ex);
        }
    }

    @Transactional
    IssuedRefreshToken issueForUser(Long userId) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("userId must be positive");
        }
        if (!userRepository.existsById(userId)) {
            throw new UnauthorizedException("User account no longer exists");
        }

        UUID familyId = UUID.randomUUID();
        String rawToken = generateRawToken();
        String tokenHash = sha256Hex(rawToken);
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.ttl());

        RefreshToken saved = refreshTokenRepository.saveAndFlush(
            RefreshToken.issue(userId, familyId, tokenHash, now, expiresAt)
        );
        return new IssuedRefreshToken(
            saved.getId(),
            saved.getUserId(),
            saved.getFamilyId(),
            rawToken,
            saved.getExpiresAt()
        );
    }

    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    IssuedRefreshToken rotate(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new InvalidRefreshTokenException(Reason.MISSING_OR_BLANK, INVALID_TOKEN_MESSAGE);
        }

        String tokenHash = sha256Hex(rawToken);
        UUID familyId = refreshTokenRepository.findFamilyIdByTokenHash(tokenHash)
            .orElseThrow(() -> new InvalidRefreshTokenException(Reason.NOT_FOUND, INVALID_TOKEN_MESSAGE));

        refreshTokenRepository.lockFamilyRoot(familyId);

        RefreshToken existing = refreshTokenRepository.findByTokenHashForUpdate(tokenHash)
            .orElseThrow(() -> new InvalidRefreshTokenException(Reason.NOT_FOUND, INVALID_TOKEN_MESSAGE));

        Instant now = clock.instant();

        // Check reuse before expiry so replaying a revoked token always revokes its entire family.
        if (existing.isRevoked()) {
            int revokedCount = refreshTokenRepository.revokeActiveByFamilyId(familyId, now);
            log.warn(
                "Refresh token reuse detected for userId={} familyId={}; revoked {} active token(s)",
                existing.getUserId(),
                familyId,
                revokedCount
            );
            throw new InvalidRefreshTokenException(Reason.REUSE_DETECTED, INVALID_TOKEN_MESSAGE);
        }

        if (existing.isExpiredAt(now)) {
            throw new InvalidRefreshTokenException(Reason.EXPIRED, INVALID_TOKEN_MESSAGE);
        }

        if (!userRepository.existsById(existing.getUserId())) {
            refreshTokenRepository.revokeActiveByFamilyId(familyId, now);
            throw new InvalidRefreshTokenException(Reason.USER_NOT_FOUND, INVALID_TOKEN_MESSAGE);
        }

        String newRawToken = generateRawToken();
        String newTokenHash = sha256Hex(newRawToken);
        Instant newExpiresAt = now.plus(properties.ttl());

        RefreshToken replacement = refreshTokenRepository.saveAndFlush(
            RefreshToken.issue(existing.getUserId(), familyId, newTokenHash, now, newExpiresAt)
        );
        existing.markReplaced(replacement.getId(), now);
        refreshTokenRepository.saveAndFlush(existing);

        return new IssuedRefreshToken(
            replacement.getId(),
            replacement.getUserId(),
            familyId,
            newRawToken,
            replacement.getExpiresAt()
        );
    }

    @Transactional
    int revokeFamilyByToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            return 0;
        }
        String tokenHash = sha256Hex(rawToken);
        Optional<UUID> familyIdOpt = refreshTokenRepository.findFamilyIdByTokenHash(tokenHash);
        if (familyIdOpt.isEmpty()) {
            return 0;
        }
        UUID familyId = familyIdOpt.get();
        refreshTokenRepository.lockFamilyRoot(familyId);
        return refreshTokenRepository.revokeActiveByFamilyId(familyId, clock.instant());
    }

    @Transactional
    int revokeAllForUser(Long userId) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("userId must be positive");
        }
        refreshTokenRepository.lockFamilyRootsForUser(userId);
        return refreshTokenRepository.revokeActiveByUserId(userId, clock.instant());
    }

    private String generateRawToken() {
        byte[] bytes = new byte[TOKEN_BYTES];
        SECURE_RANDOM.nextBytes(bytes);
        return BASE64_URL_ENCODER.encodeToString(bytes);
    }
}
