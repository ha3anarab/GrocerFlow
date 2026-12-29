package com.hassan.GrocerFlow.identity.internal;

import com.hassan.GrocerFlow.TestcontainersConfiguration;
import com.hassan.GrocerFlow.identity.internal.InvalidRefreshTokenException.Reason;
import com.hassan.GrocerFlow.shared.UnauthorizedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class RefreshTokenServiceTests {

    @Autowired
    private RefreshTokenService refreshTokenService;

    @Autowired
    private RefreshTokenProperties refreshTokenProperties;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    @AfterEach
    void cleanDatabase() {
        jdbcTemplate.execute("TRUNCATE TABLE refresh_tokens, users RESTART IDENTITY CASCADE");
    }

    @Test
    void issueForUser_storesSha256HashNeverPlaintext_with256BitEntropyAndConfiguredTtl() {
        Long userId = insertUser("alice@grocerflow.local", "alice");

        Instant before = Instant.now();
        IssuedRefreshToken issued = refreshTokenService.issueForUser(userId);
        Instant after = Instant.now();

        byte[] decoded = Base64.getUrlDecoder().decode(issued.rawToken());
        assertThat(decoded).hasSize(32);
        assertThat(issued.rawToken()).hasSize(43).doesNotContain("=", "+", "/");
        assertThat(issued.userId()).isEqualTo(userId);
        assertThat(issued.familyId()).isNotNull();

        Map<String, Object> row = jdbcTemplate.queryForMap(
            "SELECT user_id, family_id, token_hash, created_at, expires_at, revoked_at, replaced_by_id FROM refresh_tokens WHERE id = ?",
            issued.tokenId()
        );
        String expectedHash = RefreshTokenService.sha256Hex(issued.rawToken());
        assertThat(row.get("user_id")).isEqualTo(userId);
        assertThat(row.get("family_id")).isEqualTo(issued.familyId());
        assertThat(row.get("token_hash")).isEqualTo(expectedHash).isNotEqualTo(issued.rawToken());
        assertThat(row.get("revoked_at")).isNull();
        assertThat(row.get("replaced_by_id")).isNull();

        Instant createdAt = ((Timestamp) row.get("created_at")).toInstant();
        Instant expiresAt = ((Timestamp) row.get("expires_at")).toInstant();
        Duration expectedTtl = refreshTokenProperties.ttl();
        assertThat(Duration.between(createdAt, expiresAt)).isEqualTo(expectedTtl);
        assertThat(expiresAt).isBetween(before.plus(expectedTtl).minusSeconds(1), after.plus(expectedTtl).plusSeconds(1));
    }

    @Test
    void issueForUser_rejectsInvalidOrMissingUserId() {
        assertThatThrownBy(() -> refreshTokenService.issueForUser(null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> refreshTokenService.issueForUser(0L))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> refreshTokenService.issueForUser(999999L))
            .isInstanceOf(UnauthorizedException.class);
        assertThat(countTokens()).isZero();
    }

    @Test
    void rotate_validChain_rotatesInSameFamilyLinksReplacedByAndRevokesPredecessor() {
        Long userId = insertUser("chain@grocerflow.local", "chain");

        IssuedRefreshToken t1 = refreshTokenService.issueForUser(userId);
        IssuedRefreshToken t2 = refreshTokenService.rotate(t1.rawToken());
        IssuedRefreshToken t3 = refreshTokenService.rotate(t2.rawToken());

        assertThat(t2.familyId()).isEqualTo(t1.familyId());
        assertThat(t3.familyId()).isEqualTo(t1.familyId());
        assertThat(t2.rawToken()).isNotEqualTo(t1.rawToken());
        assertThat(t3.rawToken()).isNotEqualTo(t2.rawToken());

        Map<String, Object> row1 = tokenRow(t1.tokenId());
        Map<String, Object> row2 = tokenRow(t2.tokenId());
        Map<String, Object> row3 = tokenRow(t3.tokenId());

        assertThat(row1.get("revoked_at")).isNotNull();
        assertThat(row1.get("replaced_by_id")).isEqualTo(t2.tokenId());
        assertThat(row2.get("revoked_at")).isNotNull();
        assertThat(row2.get("replaced_by_id")).isEqualTo(t3.tokenId());
        assertThat(row3.get("revoked_at")).isNull();
        assertThat(row3.get("replaced_by_id")).isNull();
        assertThat(countActiveInFamily(t1.familyId())).isEqualTo(1);
    }

    @Test
    void rotate_blankOrUnknownToken_throwsUnauthorizedWithoutSideEffects() {
        Long userId = insertUser("unknown@grocerflow.local", "unknown");
        IssuedRefreshToken valid = refreshTokenService.issueForUser(userId);

        assertThatThrownBy(() -> refreshTokenService.rotate(null))
            .isInstanceOf(InvalidRefreshTokenException.class)
            .extracting(ex -> ((InvalidRefreshTokenException) ex).getReason())
            .isEqualTo(Reason.MISSING_OR_BLANK);

        assertThatThrownBy(() -> refreshTokenService.rotate("   "))
            .isInstanceOf(InvalidRefreshTokenException.class)
            .extracting(ex -> ((InvalidRefreshTokenException) ex).getReason())
            .isEqualTo(Reason.MISSING_OR_BLANK);

        assertThatThrownBy(() -> refreshTokenService.rotate("non-existent-refresh-token"))
            .isInstanceOf(InvalidRefreshTokenException.class)
            .extracting(ex -> ((InvalidRefreshTokenException) ex).getReason())
            .isEqualTo(Reason.NOT_FOUND);

        assertThat(countActiveInFamily(valid.familyId())).isEqualTo(1);
    }

    @Test
    void rotate_expiredToken_throwsExpiredUnauthorizedWithoutRevokingOtherFamilies() {
        Long userId = insertUser("expired@grocerflow.local", "expired");
        IssuedRefreshToken expired = refreshTokenService.issueForUser(userId);
        IssuedRefreshToken sibling = refreshTokenService.issueForUser(userId);

        jdbcTemplate.update(
            """
            UPDATE refresh_tokens
               SET created_at = now() - interval '8 days',
                   expires_at = now() - interval '1 hour'
             WHERE id = ?
            """,
            expired.tokenId()
        );

        assertThatThrownBy(() -> refreshTokenService.rotate(expired.rawToken()))
            .isInstanceOf(InvalidRefreshTokenException.class)
            .extracting(ex -> ((InvalidRefreshTokenException) ex).getReason())
            .isEqualTo(Reason.EXPIRED);

        assertThat(countActiveInFamily(sibling.familyId())).isEqualTo(1);
        IssuedRefreshToken rotatedSibling = refreshTokenService.rotate(sibling.rawToken());
        assertThat(rotatedSibling.familyId()).isEqualTo(sibling.familyId());
    }

    @Test
    void rotate_reusedRevokedToken_commitsFamilyRevocationAcrossExceptionAndPreservesOtherFamilies() {
        Long userId = insertUser("reuse@grocerflow.local", "reuse");
        IssuedRefreshToken t1 = refreshTokenService.issueForUser(userId);
        IssuedRefreshToken t2 = refreshTokenService.rotate(t1.rawToken());
        IssuedRefreshToken t3 = refreshTokenService.rotate(t2.rawToken());
        IssuedRefreshToken sibling = refreshTokenService.issueForUser(userId);

        assertThatThrownBy(() -> refreshTokenService.rotate(t1.rawToken()))
            .isInstanceOf(InvalidRefreshTokenException.class)
            .extracting(ex -> ((InvalidRefreshTokenException) ex).getReason())
            .isEqualTo(Reason.REUSE_DETECTED);

        // Must be committed despite the thrown 401 exception (noRollbackFor).
        assertThat(countActiveInFamily(t1.familyId())).isZero();
        assertThat(tokenRow(t3.tokenId()).get("revoked_at")).isNotNull();

        assertThatThrownBy(() -> refreshTokenService.rotate(t3.rawToken()))
            .isInstanceOf(InvalidRefreshTokenException.class)
            .extracting(ex -> ((InvalidRefreshTokenException) ex).getReason())
            .isEqualTo(Reason.REUSE_DETECTED);

        // Sibling session family for the same user stays intact.
        assertThat(countActiveInFamily(sibling.familyId())).isEqualTo(1);
        IssuedRefreshToken siblingRotated = refreshTokenService.rotate(sibling.rawToken());
        assertThat(siblingRotated.familyId()).isEqualTo(sibling.familyId());
    }

    @Test
    void revokeFamilyByToken_revokesActiveTokensInFamilyAndIsIdempotent() {
        Long userId = insertUser("logout@grocerflow.local", "logout");
        IssuedRefreshToken familyA1 = refreshTokenService.issueForUser(userId);
        IssuedRefreshToken familyA2 = refreshTokenService.rotate(familyA1.rawToken());
        IssuedRefreshToken familyB = refreshTokenService.issueForUser(userId);

        assertThat(refreshTokenService.revokeFamilyByToken(null)).isZero();
        assertThat(refreshTokenService.revokeFamilyByToken("   ")).isZero();
        assertThat(refreshTokenService.revokeFamilyByToken("unknown")).isZero();

        int revoked = refreshTokenService.revokeFamilyByToken(familyA2.rawToken());
        assertThat(revoked).isEqualTo(1);
        assertThat(countActiveInFamily(familyA1.familyId())).isZero();
        assertThat(refreshTokenService.revokeFamilyByToken(familyA2.rawToken())).isZero();

        assertThat(countActiveInFamily(familyB.familyId())).isEqualTo(1);
    }

    @Test
    void revokeAllForUser_revokesAllFamiliesOfTargetUserOnly() {
        Long userA = insertUser("usera@grocerflow.local", "usera");
        Long userB = insertUser("userb@grocerflow.local", "userb");

        IssuedRefreshToken a1 = refreshTokenService.issueForUser(userA);
        IssuedRefreshToken a2 = refreshTokenService.issueForUser(userA);
        IssuedRefreshToken b1 = refreshTokenService.issueForUser(userB);

        int revoked = refreshTokenService.revokeAllForUser(userA);
        assertThat(revoked).isEqualTo(2);
        assertThat(countActiveInFamily(a1.familyId())).isZero();
        assertThat(countActiveInFamily(a2.familyId())).isZero();
        assertThat(countActiveInFamily(b1.familyId())).isEqualTo(1);
        assertThat(refreshTokenService.revokeAllForUser(userA)).isZero();
    }

    @Test
    void rotate_concurrentSixThreadsSameToken_exactlyOneRotatesAndReuseRevokesFamily() throws Exception {
        Long userId = insertUser("race6@grocerflow.local", "race6");
        IssuedRefreshToken t1 = refreshTokenService.issueForUser(userId);

        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            tasks.add(() -> {
                try {
                    refreshTokenService.rotate(t1.rawToken());
                    return "ROTATED";
                } catch (InvalidRefreshTokenException ex) {
                    return ex.getReason().name();
                }
            });
        }

        List<String> outcomes = runConcurrently(tasks);
        assertThat(outcomes.stream().filter("ROTATED"::equals).count()).isEqualTo(1);
        assertThat(outcomes.stream().filter(Reason.REUSE_DETECTED.name()::equals).count()).isEqualTo(5);
        assertThat(countActiveInFamily(t1.familyId())).isZero();
    }

    @Test
    void rotate_concurrentReplayOfRevokedTokenVsActiveRotation_neverLeavesActiveToken() throws Exception {
        Long userId = insertUser("replayrace@grocerflow.local", "replayrace");

        for (int round = 0; round < 5; round++) {
            IssuedRefreshToken t1 = refreshTokenService.issueForUser(userId);
            IssuedRefreshToken t2 = refreshTokenService.rotate(t1.rawToken());

            List<String> outcomes = runConcurrently(List.of(
                () -> {
                    try {
                        refreshTokenService.rotate(t2.rawToken());
                        return "ACTIVE_ROTATED";
                    } catch (InvalidRefreshTokenException ex) {
                        return "ACTIVE_" + ex.getReason().name();
                    }
                },
                () -> {
                    try {
                        refreshTokenService.rotate(t1.rawToken());
                        return "REPLAY_ROTATED";
                    } catch (InvalidRefreshTokenException ex) {
                        return "REPLAY_" + ex.getReason().name();
                    }
                }
            ));

            assertThat(outcomes).contains("REPLAY_" + Reason.REUSE_DETECTED.name());
            assertThat(outcomes).doesNotContain("REPLAY_ROTATED");
            assertThat(countActiveInFamily(t1.familyId())).isZero();
        }
    }

    @Test
    void revokeAllForUser_concurrentWithRotationsAcrossMultipleFamilies_completesWithoutDeadlock() throws Exception {
        Long userId = insertUser("deadlock@grocerflow.local", "deadlock");
        IssuedRefreshToken f1 = refreshTokenService.issueForUser(userId);
        IssuedRefreshToken f2 = refreshTokenService.issueForUser(userId);

        List<String> outcomes = runConcurrently(List.of(
            () -> {
                try {
                    refreshTokenService.rotate(f1.rawToken());
                    return "F1_ROTATED";
                } catch (InvalidRefreshTokenException ex) {
                    return "F1_" + ex.getReason().name();
                }
            },
            () -> {
                try {
                    refreshTokenService.rotate(f2.rawToken());
                    return "F2_ROTATED";
                } catch (InvalidRefreshTokenException ex) {
                    return "F2_" + ex.getReason().name();
                }
            },
            () -> "REVOKED_" + refreshTokenService.revokeAllForUser(userId)
        ));

        assertThat(outcomes).hasSize(3);
        assertThat(outcomes.stream().anyMatch(s -> s.startsWith("REVOKED_"))).isTrue();
    }

    private Long insertUser(String email, String username) {
        return jdbcTemplate.queryForObject(
            "INSERT INTO users (email, username, password_hash, full_name, role) VALUES (?, ?, 'hash', 'Refresh Test', 'CUSTOMER') RETURNING id",
            Long.class,
            email,
            username
        );
    }

    private Map<String, Object> tokenRow(Long id) {
        return jdbcTemplate.queryForMap(
            "SELECT user_id, family_id, token_hash, created_at, expires_at, revoked_at, replaced_by_id FROM refresh_tokens WHERE id = ?",
            id
        );
    }

    private int countTokens() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM refresh_tokens", Integer.class);
        return count != null ? count : 0;
    }

    private int countActiveInFamily(UUID familyId) {
        Integer count = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM refresh_tokens WHERE family_id = ? AND revoked_at IS NULL",
            Integer.class,
            familyId
        );
        return count != null ? count : 0;
    }

    private <T> List<T> runConcurrently(List<Callable<T>> tasks) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>(tasks.size());
            for (Callable<T> task : tasks) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting for concurrent start");
                    }
                    return task.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<T> results = new ArrayList<>(tasks.size());
            for (Future<T> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }
    }
}
