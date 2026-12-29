package com.hassan.GrocerFlow.identity.internal;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RefreshTokenUnitTests {

    private static final String VALID_HASH = "a".repeat(64);
    private static final Instant CREATED_AT = Instant.parse("2026-12-29T12:00:00Z");
    private static final Instant EXPIRES_AT = CREATED_AT.plus(Duration.ofDays(7));

    @Test
    void refreshTokenProperties_validatesPositiveTtl() {
        assertThat(new RefreshTokenProperties(Duration.ofDays(7)).ttl()).isEqualTo(Duration.ofDays(7));
        assertThatThrownBy(() -> new RefreshTokenProperties(null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RefreshTokenProperties(Duration.ZERO))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RefreshTokenProperties(Duration.ofSeconds(-1)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void sha256Hex_matchesNistVector() {
        assertThat(RefreshTokenService.sha256Hex("abc"))
            .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThatThrownBy(() -> RefreshTokenService.sha256Hex(null))
            .isInstanceOf(NullPointerException.class);
    }

    @Test
    void issue_validatesInvariants() {
        UUID familyId = UUID.randomUUID();
        RefreshToken token = RefreshToken.issue(1L, familyId, VALID_HASH, CREATED_AT, EXPIRES_AT);
        assertThat(token.getUserId()).isEqualTo(1L);
        assertThat(token.getFamilyId()).isEqualTo(familyId);
        assertThat(token.getTokenHash()).isEqualTo(VALID_HASH);
        assertThat(token.getCreatedAt()).isEqualTo(CREATED_AT);
        assertThat(token.getExpiresAt()).isEqualTo(EXPIRES_AT);
        assertThat(token.isRevoked()).isFalse();

        assertThatThrownBy(() -> RefreshToken.issue(0L, familyId, VALID_HASH, CREATED_AT, EXPIRES_AT))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefreshToken.issue(1L, null, VALID_HASH, CREATED_AT, EXPIRES_AT))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefreshToken.issue(1L, familyId, "A".repeat(64), CREATED_AT, EXPIRES_AT))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefreshToken.issue(1L, familyId, "short", CREATED_AT, EXPIRES_AT))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefreshToken.issue(1L, familyId, VALID_HASH, null, EXPIRES_AT))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefreshToken.issue(1L, familyId, VALID_HASH, CREATED_AT, CREATED_AT))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void isExpiredAt_treatsExactExpiryAsExpired() {
        RefreshToken token = RefreshToken.issue(1L, UUID.randomUUID(), VALID_HASH, CREATED_AT, EXPIRES_AT);
        assertThat(token.isExpiredAt(EXPIRES_AT.minusMillis(1))).isFalse();
        assertThat(token.isExpiredAt(EXPIRES_AT)).isTrue();
        assertThat(token.isExpiredAt(EXPIRES_AT.plusMillis(1))).isTrue();
    }

    @Test
    void markReplaced_setsFieldsAndRejectsInvalidTransitions() {
        RefreshToken unpersisted = RefreshToken.issue(1L, UUID.randomUUID(), VALID_HASH, CREATED_AT, EXPIRES_AT);
        assertThatThrownBy(() -> unpersisted.markReplaced(2L, CREATED_AT.plusSeconds(10)))
            .isInstanceOf(IllegalStateException.class);

        RefreshToken token = RefreshToken.issue(1L, UUID.randomUUID(), VALID_HASH, CREATED_AT, EXPIRES_AT);
        ReflectionTestUtils.setField(token, "id", 10L);

        assertThatThrownBy(() -> token.markReplaced(10L, CREATED_AT.plusSeconds(10)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> token.markReplaced(0L, CREATED_AT.plusSeconds(10)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> token.markReplaced(11L, null))
            .isInstanceOf(IllegalArgumentException.class);

        Instant revokedAt = CREATED_AT.plusSeconds(60);
        token.markReplaced(11L, revokedAt);
        assertThat(token.isRevoked()).isTrue();
        assertThat(token.getRevokedAt()).isEqualTo(revokedAt);
        assertThat(token.getReplacedById()).isEqualTo(11L);

        assertThatThrownBy(() -> token.markReplaced(12L, revokedAt.plusSeconds(5)))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void revoke_isIdempotentAndPreservesFirstTimestamp() {
        RefreshToken token = RefreshToken.issue(1L, UUID.randomUUID(), VALID_HASH, CREATED_AT, EXPIRES_AT);
        Instant first = CREATED_AT.plusSeconds(30);
        Instant second = CREATED_AT.plusSeconds(90);

        token.revoke(first);
        token.revoke(second);

        assertThat(token.isRevoked()).isTrue();
        assertThat(token.getRevokedAt()).isEqualTo(first);
    }
}
