package com.hassan.GrocerFlow.identity.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

@Entity
@Table(name = "refresh_tokens")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class RefreshToken {

    private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-f]{64}$");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "family_id", nullable = false, updatable = false)
    private UUID familyId;

    @Column(name = "token_hash", nullable = false, unique = true, updatable = false, length = 64)
    private String tokenHash;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "revoked_at")
    private Instant revokedAt;

    @Column(name = "replaced_by_id")
    private Long replacedById;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    private RefreshToken(Long userId, UUID familyId, String tokenHash, Instant createdAt, Instant expiresAt) {
        this.userId = userId;
        this.familyId = familyId;
        this.tokenHash = tokenHash;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    static RefreshToken issue(Long userId, UUID familyId, String tokenHash, Instant createdAt, Instant expiresAt) {
        if (userId == null || userId <= 0) {
            throw new IllegalArgumentException("userId must be positive");
        }
        if (familyId == null) {
            throw new IllegalArgumentException("familyId must not be null");
        }
        if (tokenHash == null || !SHA256_HEX.matcher(tokenHash).matches()) {
            throw new IllegalArgumentException("tokenHash must be a 64-character lowercase SHA-256 hex string");
        }
        if (createdAt == null) {
            throw new IllegalArgumentException("createdAt must not be null");
        }
        if (expiresAt == null || !expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException("expiresAt must be after createdAt");
        }
        return new RefreshToken(userId, familyId, tokenHash, createdAt, expiresAt);
    }

    boolean isRevoked() {
        return revokedAt != null;
    }

    boolean isExpiredAt(Instant now) {
        Objects.requireNonNull(now, "now must not be null");
        return !expiresAt.isAfter(now);
    }

    void markReplaced(Long replacementId, Instant revokedAt) {
        if (this.id == null) {
            throw new IllegalStateException("Cannot replace an unpersisted refresh token");
        }
        if (this.revokedAt != null) {
            throw new IllegalStateException("Cannot replace an already revoked refresh token");
        }
        if (replacementId == null || replacementId <= 0) {
            throw new IllegalArgumentException("replacementId must be positive");
        }
        if (replacementId.equals(this.id)) {
            throw new IllegalArgumentException("Refresh token cannot replace itself");
        }
        if (revokedAt == null) {
            throw new IllegalArgumentException("revokedAt must not be null");
        }
        this.revokedAt = revokedAt;
        this.replacedById = replacementId;
    }

    void revoke(Instant revokedAt) {
        Objects.requireNonNull(revokedAt, "revokedAt must not be null");
        if (this.revokedAt == null) {
            this.revokedAt = revokedAt;
        }
    }
}
