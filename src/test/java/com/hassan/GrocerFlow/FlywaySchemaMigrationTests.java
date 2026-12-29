package com.hassan.GrocerFlow;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class FlywaySchemaMigrationTests {

    private final DataSource dataSource;
    private final JdbcTemplate jdbcTemplate;

    @Autowired
    FlywaySchemaMigrationTests(DataSource dataSource) {
        this.dataSource = dataSource;
        this.jdbcTemplate = new JdbcTemplate(dataSource);
    }

    @Test
    void phase0TablesIncludingUsersExistWithoutDevSeed() {
        List<String> tables = jdbcTemplate.queryForList(
                """
                SELECT table_name
                FROM information_schema.tables
                WHERE table_schema = 'public'
                  AND table_type = 'BASE TABLE'
                """,
                String.class
        );

        assertThat(tables).contains(
                "users",
                "refresh_tokens",
                "categories",
                "products",
                "stock",
                "stock_movements",
                "reservations",
                "carts",
                "cart_items",
                "orders",
                "order_items",
                "order_status_history"
        );

        Integer categoryCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM categories", Integer.class);
        Integer userCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users", Integer.class);
        Integer refreshTokenCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM refresh_tokens", Integer.class);
        assertThat(categoryCount).isZero();
        assertThat(userCount).isZero();
        assertThat(refreshTokenCount).isZero();
    }

    @Test
    @Transactional
    void rejectsInvalidUserRole() {
        assertThatThrownBy(() ->
                jdbcTemplate.update(
                        "INSERT INTO users (email, username, password_hash, full_name, role) VALUES (?, ?, ?, ?, ?)",
                        "bad@grocerflow.local", "badrole", "hash", "Bad Role", "SUPERADMIN"
                )
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void rejectsDuplicateUserEmail() {
        jdbcTemplate.update(
                "INSERT INTO users (email, username, password_hash, full_name, role) VALUES (?, ?, ?, ?, 'CUSTOMER')",
                "dup@grocerflow.local", "dupuser", "hash", "Dup User"
        );

        assertThatThrownBy(() ->
                jdbcTemplate.update(
                        "INSERT INTO users (email, username, password_hash, full_name, role) VALUES (?, ?, ?, ?, 'CUSTOMER')",
                        "dup@grocerflow.local", "otheruser", "hash", "Dup Email"
                )
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void rejectsDuplicateUsername() {
        jdbcTemplate.update(
                "INSERT INTO users (email, username, password_hash, full_name, role) VALUES (?, ?, ?, ?, 'CUSTOMER')",
                "dup2@grocerflow.local", "dupuser2", "hash", "Dup User"
        );

        assertThatThrownBy(() ->
                jdbcTemplate.update(
                        "INSERT INTO users (email, username, password_hash, full_name, role) VALUES (?, ?, ?, ?, 'CUSTOMER')",
                        "other2@grocerflow.local", "dupuser2", "hash", "Dup Username"
                )
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void rejectsNegativeStockQuantity() {
        assertThatThrownBy(() ->
                jdbcTemplate.update(
                        "INSERT INTO stock (product_id, quantity_on_hand) VALUES (?, ?)",
                        101L, -1
                )
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void rejectsInvalidStockMovementDeltaSign() {
        Long stockId = jdbcTemplate.queryForObject(
                "INSERT INTO stock (product_id, quantity_on_hand) VALUES (?, ?) RETURNING id",
                Long.class,
                102L, 10
        );

        assertThatThrownBy(() ->
                jdbcTemplate.update(
                        "INSERT INTO stock_movements (stock_id, product_id, type, quantity_delta, reference) VALUES (?, ?, 'OUT', ?, 'TEST:SIGN')",
                        stockId, 102L, 5
                )
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void rejectsReleasedReservationWithoutReleasedAt() {
        UUID orderId = UUID.randomUUID();

        assertThatThrownBy(() ->
                jdbcTemplate.update(
                        "INSERT INTO reservations (order_id, product_id, quantity, status, released_at) VALUES (?, ?, ?, 'RELEASED', NULL)",
                        orderId, 103L, 2
                )
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void rejectsDuplicateOrderItemForSameOrderAndProduct() {
        UUID orderId = jdbcTemplate.queryForObject(
                "INSERT INTO orders (idempotency_key, status, total_amount) VALUES (?, 'PENDING', 10.00) RETURNING id",
                UUID.class,
                UUID.randomUUID().toString()
        );

        jdbcTemplate.update(
                "INSERT INTO order_items (order_id, product_id, quantity, unit_price) VALUES (?, ?, 1, 10.00)",
                orderId, 104L
        );

        assertThatThrownBy(() ->
                jdbcTemplate.update(
                        "INSERT INTO order_items (order_id, product_id, quantity, unit_price) VALUES (?, ?, 2, 10.00)",
                        orderId, 104L
                )
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void rejectsDuplicateCategoryNameIgnoringCase() {
        jdbcTemplate.update("INSERT INTO categories (name) VALUES (?)", "Dairy");

        assertThatThrownBy(() ->
                jdbcTemplate.update("INSERT INTO categories (name) VALUES (?)", "dairy")
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void ordersV4ColumnsAndExpandedStatusConstraintEnforced() {
        for (String status : List.of("PENDING", "CONFIRMED", "PICKING", "PACKED", "OUT_FOR_DELIVERY", "DELIVERED", "CANCELLED")) {
            UUID orderId = jdbcTemplate.queryForObject(
                    "INSERT INTO orders (idempotency_key, status, total_amount) VALUES (?, ?, 12.50) RETURNING id",
                    UUID.class,
                    UUID.randomUUID().toString(),
                    status
            );
            Long version = jdbcTemplate.queryForObject("SELECT version FROM orders WHERE id = ?", Long.class, orderId);
            Object updatedAt = jdbcTemplate.queryForObject("SELECT updated_at FROM orders WHERE id = ?", Object.class, orderId);
            assertThat(version).isZero();
            assertThat(updatedAt).isNotNull();
        }

        assertThatThrownBy(() ->
                jdbcTemplate.update(
                        "INSERT INTO orders (idempotency_key, status, total_amount) VALUES (?, 'SHIPPED', 12.50)",
                        UUID.randomUUID().toString()
                )
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void orderStatusHistoryV4ActorColumnsAndConstraintsEnforced() {
        UUID orderId = jdbcTemplate.queryForObject(
                "INSERT INTO orders (idempotency_key, status, total_amount) VALUES (?, 'PENDING', 10.00) RETURNING id",
                UUID.class,
                UUID.randomUUID().toString()
        );

        jdbcTemplate.update(
                "INSERT INTO order_status_history (order_id, status, reason, actor_id, actor_role) VALUES (?, 'PENDING', 'legacy-null', NULL, NULL)",
                orderId
        );
        jdbcTemplate.update(
                "INSERT INTO order_status_history (order_id, status, reason, actor_id, actor_role) VALUES (?, 'CONFIRMED', 'sys', NULL, 'SYSTEM')",
                orderId
        );
        jdbcTemplate.update(
                "INSERT INTO order_status_history (order_id, status, reason, actor_id, actor_role) VALUES (?, 'PICKING', 'adm', 99, 'ADMIN')",
                orderId
        );
        jdbcTemplate.update(
                "INSERT INTO order_status_history (order_id, status, reason, actor_id, actor_role) VALUES (?, 'CANCELLED', 'cust', 42, 'CUSTOMER')",
                orderId
        );

        assertThatThrownBy(() ->
                jdbcTemplate.update(
                        "INSERT INTO order_status_history (order_id, status, reason, actor_id, actor_role) VALUES (?, 'SHIPPED', 'bad status', NULL, 'SYSTEM')",
                        orderId
                )
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void orderStatusHistoryV4RejectsInvalidActorRole() {
        UUID orderId = jdbcTemplate.queryForObject(
                "INSERT INTO orders (idempotency_key, status, total_amount) VALUES (?, 'PENDING', 10.00) RETURNING id",
                UUID.class,
                UUID.randomUUID().toString()
        );

        assertThatThrownBy(() ->
                jdbcTemplate.update(
                        "INSERT INTO order_status_history (order_id, status, reason, actor_id, actor_role) VALUES (?, 'PICKING', 'bad role', 1, 'SUPERADMIN')",
                        orderId
                )
        ).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @Transactional
    void refreshTokensV5RejectsInvalidTokenHashFormat() {
        Long userId = insertTestUser("hashfmt@grocerflow.local", "hashfmt");
        UUID familyId = UUID.randomUUID();

        for (String badHash : List.of("not-hex", "a".repeat(63), "A".repeat(64))) {
            assertConstraintViolation(() ->
                    jdbcTemplate.update(
                            """
                            INSERT INTO refresh_tokens (user_id, family_id, token_hash, expires_at)
                            VALUES (?, ?, ?, now() + interval '7 days')
                            """,
                            userId, familyId, badHash
                    )
            );
        }
    }

    @Test
    @Transactional
    void refreshTokensV5RejectsDuplicateTokenHash() {
        Long userId = insertTestUser("duphash@grocerflow.local", "duphash");
        String tokenHash = "a".repeat(64);

        jdbcTemplate.update(
                """
                INSERT INTO refresh_tokens (user_id, family_id, token_hash, expires_at)
                VALUES (?, ?, ?, now() + interval '7 days')
                """,
                userId, UUID.randomUUID(), tokenHash
        );

        assertConstraintViolation(() ->
                jdbcTemplate.update(
                        """
                        INSERT INTO refresh_tokens (user_id, family_id, token_hash, expires_at)
                        VALUES (?, ?, ?, now() + interval '7 days')
                        """,
                        userId, UUID.randomUUID(), tokenHash
                )
        );
    }

    @Test
    @Transactional
    void refreshTokensV5RejectsReplacedWithoutRevokedAtAndSelfReplacement() {
        Long userId = insertTestUser("replchk@grocerflow.local", "replchk");
        UUID familyId = UUID.randomUUID();

        Long t1 = jdbcTemplate.queryForObject(
                """
                INSERT INTO refresh_tokens (user_id, family_id, token_hash, expires_at)
                VALUES (?, ?, ?, now() + interval '7 days') RETURNING id
                """,
                Long.class, userId, familyId, "1".repeat(64)
        );
        Long t2 = jdbcTemplate.queryForObject(
                """
                INSERT INTO refresh_tokens (user_id, family_id, token_hash, expires_at)
                VALUES (?, ?, ?, now() + interval '7 days') RETURNING id
                """,
                Long.class, userId, familyId, "2".repeat(64)
        );
        Long t3 = jdbcTemplate.queryForObject(
                """
                INSERT INTO refresh_tokens (user_id, family_id, token_hash, expires_at)
                VALUES (?, ?, ?, now() + interval '7 days') RETURNING id
                """,
                Long.class, userId, familyId, "3".repeat(64)
        );

        // replaced_by_id without revoked_at -> CHECK violation
        assertConstraintViolation(() ->
                jdbcTemplate.update(
                        "UPDATE refresh_tokens SET replaced_by_id = ?, revoked_at = NULL WHERE id = ?",
                        t2, t1
                )
        );

        // self-replacement -> CHECK violation
        assertConstraintViolation(() ->
                jdbcTemplate.update(
                        "UPDATE refresh_tokens SET replaced_by_id = ?, revoked_at = now() WHERE id = ?",
                        t1, t1
                )
        );

        // valid replacement t1 -> t2 succeeds, but reusing t2 as replacement for t3 violates partial unique index
        jdbcTemplate.update(
                "UPDATE refresh_tokens SET replaced_by_id = ?, revoked_at = now() WHERE id = ?",
                t2, t1
        );
        assertConstraintViolation(() ->
                jdbcTemplate.update(
                        "UPDATE refresh_tokens SET replaced_by_id = ?, revoked_at = now() WHERE id = ?",
                        t2, t3
                )
        );
    }

    @Test
    @Transactional
    void refreshTokensV5RejectsExpiryNotAfterCreatedAt() {
        Long userId = insertTestUser("expchk@grocerflow.local", "expchk");

        assertConstraintViolation(() ->
                jdbcTemplate.update(
                        """
                        INSERT INTO refresh_tokens (user_id, family_id, token_hash, created_at, expires_at)
                        VALUES (?, ?, ?, '2026-12-29T12:00:00Z', '2026-12-29T12:00:00Z')
                        """,
                        userId, UUID.randomUUID(), "b".repeat(64)
                )
        );

        assertConstraintViolation(() ->
                jdbcTemplate.update(
                        """
                        INSERT INTO refresh_tokens (user_id, family_id, token_hash, created_at, expires_at)
                        VALUES (?, ?, ?, '2026-12-29T12:00:00Z', '2026-12-29T11:59:59Z')
                        """,
                        userId, UUID.randomUUID(), "c".repeat(64)
                )
        );
    }

    private void assertConstraintViolation(Runnable statement) {
        Connection connection = DataSourceUtils.getConnection(dataSource);
        Savepoint savepoint;
        try {
            savepoint = connection.setSavepoint();
        } catch (SQLException ex) {
            throw new IllegalStateException("Failed to create savepoint", ex);
        }
        try {
            assertThatThrownBy(statement::run)
                    .isInstanceOf(DataIntegrityViolationException.class);
        } finally {
            try {
                connection.rollback(savepoint);
                connection.releaseSavepoint(savepoint);
            } catch (SQLException ex) {
                throw new IllegalStateException("Failed to roll back savepoint", ex);
            }
        }
    }

    @Test
    @Transactional
    void refreshTokensV5CascadesDeleteWhenUserDeletedWithRotationChain() {
        Long userId = insertTestUser("cascade@grocerflow.local", "cascade");
        UUID familyId = UUID.randomUUID();

        Long t1 = jdbcTemplate.queryForObject(
                """
                INSERT INTO refresh_tokens (user_id, family_id, token_hash, expires_at)
                VALUES (?, ?, ?, now() + interval '7 days') RETURNING id
                """,
                Long.class, userId, familyId, "d".repeat(64)
        );
        Long t2 = jdbcTemplate.queryForObject(
                """
                INSERT INTO refresh_tokens (user_id, family_id, token_hash, expires_at)
                VALUES (?, ?, ?, now() + interval '7 days') RETURNING id
                """,
                Long.class, userId, familyId, "e".repeat(64)
        );
        jdbcTemplate.update(
                "UPDATE refresh_tokens SET replaced_by_id = ?, revoked_at = now() WHERE id = ?",
                t2, t1
        );

        int deletedUsers = jdbcTemplate.update("DELETE FROM users WHERE id = ?", userId);
        assertThat(deletedUsers).isEqualTo(1);
        Integer remainingTokens = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM refresh_tokens WHERE user_id = ?",
                Integer.class,
                userId
        );
        assertThat(remainingTokens).isZero();
    }

    private Long insertTestUser(String email, String username) {
        return jdbcTemplate.queryForObject(
                "INSERT INTO users (email, username, password_hash, full_name, role) VALUES (?, ?, 'hash', 'Schema Test', 'CUSTOMER') RETURNING id",
                Long.class,
                email,
                username
        );
    }
}
