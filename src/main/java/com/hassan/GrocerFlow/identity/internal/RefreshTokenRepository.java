package com.hassan.GrocerFlow.identity.internal;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {

    @Query("SELECT rt.familyId FROM RefreshToken rt WHERE rt.tokenHash = :tokenHash")
    Optional<UUID> findFamilyIdByTokenHash(@Param("tokenHash") String tokenHash);

    @Query(
        value = "SELECT id FROM refresh_tokens WHERE family_id = :familyId ORDER BY id ASC LIMIT 1 FOR UPDATE",
        nativeQuery = true
    )
    Optional<Long> lockFamilyRoot(@Param("familyId") UUID familyId);

    @Query(
        value = """
            SELECT id
            FROM refresh_tokens
            WHERE id IN (
                SELECT MIN(id)
                FROM refresh_tokens
                WHERE user_id = :userId
                GROUP BY family_id
            )
            ORDER BY id ASC
            FOR UPDATE
            """,
        nativeQuery = true
    )
    List<Long> lockFamilyRootsForUser(@Param("userId") Long userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT rt FROM RefreshToken rt WHERE rt.tokenHash = :tokenHash")
    Optional<RefreshToken> findByTokenHashForUpdate(@Param("tokenHash") String tokenHash);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        UPDATE RefreshToken rt
           SET rt.revokedAt = :revokedAt
         WHERE rt.familyId = :familyId
           AND rt.revokedAt IS NULL
        """)
    int revokeActiveByFamilyId(@Param("familyId") UUID familyId, @Param("revokedAt") Instant revokedAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
        UPDATE RefreshToken rt
           SET rt.revokedAt = :revokedAt
         WHERE rt.userId = :userId
           AND rt.revokedAt IS NULL
        """)
    int revokeActiveByUserId(@Param("userId") Long userId, @Param("revokedAt") Instant revokedAt);
}
