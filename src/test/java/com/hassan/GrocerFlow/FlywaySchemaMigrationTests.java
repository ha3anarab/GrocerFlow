package com.hassan.GrocerFlow;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(TestcontainersConfiguration.class)
@SpringBootTest
class FlywaySchemaMigrationTests {

    private final JdbcTemplate jdbcTemplate;

    @Autowired
    FlywaySchemaMigrationTests(DataSource dataSource) {
        this.jdbcTemplate = new JdbcTemplate(dataSource);
    }

    @Test
    void phase0TablesExistWithoutUsersOrDevSeed() {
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
        assertThat(tables).doesNotContain("users");

        Integer categoryCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM categories", Integer.class);
        assertThat(categoryCount).isZero();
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
}
