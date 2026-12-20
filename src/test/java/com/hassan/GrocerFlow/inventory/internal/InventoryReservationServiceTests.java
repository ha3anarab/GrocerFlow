package com.hassan.GrocerFlow.inventory.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hassan.GrocerFlow.TestcontainersConfiguration;
import com.hassan.GrocerFlow.inventory.InventoryApi;
import com.hassan.GrocerFlow.inventory.ReservationLine;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Service-level tests for {@link InventoryApi#reserveForOrder} (ADR-004).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class InventoryReservationServiceTests {

    private static final long PRODUCT_A = 1001L;
    private static final long PRODUCT_B = 1002L;

    @Autowired
    private InventoryApi inventoryApi;

    @Autowired
    private StockRepository stockRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @BeforeEach
    @AfterEach
    void cleanDatabase() {
        jdbcTemplate.execute("TRUNCATE TABLE reservations, stock_movements, stock RESTART IDENTITY CASCADE");
    }

    @Test
    void reserveForOrder_invalidInput_throwsIllegalArgumentAndWritesNothing() {
        insertStock(PRODUCT_A, 10);
        UUID orderId = UUID.randomUUID();

        assertThatThrownBy(() -> inventoryApi.reserveForOrder(null, List.of(new ReservationLine(PRODUCT_A, 1))))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> inventoryApi.reserveForOrder(orderId, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> inventoryApi.reserveForOrder(orderId, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> inventoryApi.reserveForOrder(
            orderId,
            List.of(new ReservationLine(PRODUCT_A, 1), new ReservationLine(PRODUCT_A, 2))
        )).isInstanceOf(IllegalArgumentException.class);

        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(10);
        assertThat(version(PRODUCT_A)).isZero();
        assertThat(count("reservations")).isZero();
        assertThat(count("stock_movements")).isZero();
    }

    @Test
    void reservationLine_rejectsNullProductAndNonPositiveQuantity() {
        assertThatThrownBy(() -> new ReservationLine(null, 1)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new ReservationLine(PRODUCT_A, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReservationLine(PRODUCT_A, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reserveForOrder_unsortedLines_reservesAllAndWritesLedgerAndReservations() {
        insertStock(PRODUCT_A, 5);
        insertStock(PRODUCT_B, 5);
        UUID orderId = UUID.randomUUID();

        // Caller passes lines in descending product order; the service must still reserve all of them.
        inventoryApi.reserveForOrder(orderId, List.of(new ReservationLine(PRODUCT_B, 2), new ReservationLine(PRODUCT_A, 3)));

        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(2);
        assertThat(quantityOnHand(PRODUCT_B)).isEqualTo(3);
        assertThat(version(PRODUCT_A)).isEqualTo(1);
        assertThat(version(PRODUCT_B)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM reservations WHERE order_id = ? AND status = 'ACTIVE'", Integer.class, orderId
        )).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE type = 'OUT' AND reference = ?", Integer.class, "ORDER:" + orderId
        )).isEqualTo(2);
    }

    /**
     * ADR-004 claim: the conditional UPDATE bumps {@code version}, so a manual movement working on a stale
     * {@code Stock} entity (JPA {@code @Version}) fails instead of silently overwriting the reservation.
     * Without {@code version = version + 1} the stale write below would succeed and set quantity to 8 (lost update).
     */
    @Test
    void conditionalUpdate_bumpsVersion_soStaleManualMovementFailsInsteadOfLosingUpdate() throws Exception {
        insertStock(PRODUCT_A, 10);
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                // 1) Manual-movement transaction loads the entity: quantity=10, version=0.
                Stock stale = stockRepository.findByProductId(PRODUCT_A).orElseThrow();
                assertThat(stale.getVersion()).isZero();

                // 2) A checkout commits in a separate transaction/connection: quantity=7, version=1.
                try {
                    executor.submit(() -> inventoryApi.reserveForOrder(
                        UUID.randomUUID(), List.of(new ReservationLine(PRODUCT_A, 3))
                    )).get(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }

                // 3) The stale entity is written back: optimistic lock must reject it.
                stale.applyDelta(-2);
                stockRepository.saveAndFlush(stale);
            })).isInstanceOf(ObjectOptimisticLockingFailureException.class);
        } finally {
            executor.shutdownNow();
        }

        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(7);
        assertThat(version(PRODUCT_A)).isEqualTo(1);
    }

    private void insertStock(long productId, int quantity) {
        jdbcTemplate.update("INSERT INTO stock (product_id, quantity_on_hand) VALUES (?, ?)", productId, quantity);
    }

    private int quantityOnHand(long productId) {
        return jdbcTemplate.queryForObject("SELECT quantity_on_hand FROM stock WHERE product_id = ?", Integer.class, productId);
    }

    private long version(long productId) {
        return jdbcTemplate.queryForObject("SELECT version FROM stock WHERE product_id = ?", Long.class, productId);
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
