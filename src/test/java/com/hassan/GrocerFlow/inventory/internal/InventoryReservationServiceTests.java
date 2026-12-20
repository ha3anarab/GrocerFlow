package com.hassan.GrocerFlow.inventory.internal;

import com.hassan.GrocerFlow.TestcontainersConfiguration;
import com.hassan.GrocerFlow.inventory.InventoryApi;
import com.hassan.GrocerFlow.inventory.ReservationLine;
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

import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

    /**
     * ADR-004 deterministic lock-ordering proof: even when caller passes lines in descending order
     * ({@code [PRODUCT_B, PRODUCT_A]}), {@code reserveForOrder} acquires the lock on {@code PRODUCT_A} first.
     * While blocked on {@code PRODUCT_A}, {@code PRODUCT_B} must remain unlocked ({@code FOR UPDATE NOWAIT} succeeds).
     */
    @Test
    void reserveForOrder_locksProductsInAscendingIdOrder_regardlessOfInputOrder() throws Exception {
        assertThat(PRODUCT_A).isLessThan(PRODUCT_B);
        insertStock(PRODUCT_A, 10);
        insertStock(PRODUCT_B, 10);
        UUID orderId = UUID.randomUUID();

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch blockerLockedA = new CountDownLatch(1);
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        AtomicReference<Integer> blockerPid = new AtomicReference<>();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> blockerFuture = executor.submit(() -> tx.executeWithoutResult(status -> {
                blockerPid.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                jdbcTemplate.queryForObject(
                    "SELECT id FROM stock WHERE product_id = ? FOR UPDATE",
                    Long.class,
                    PRODUCT_A
                );
                blockerLockedA.countDown();
                try {
                    if (!releaseBlocker.await(15, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting to release blocker lock on PRODUCT_A");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(e);
                }
            }));

            assertThat(blockerLockedA.await(5, TimeUnit.SECONDS)).isTrue();
            Integer pid = blockerPid.get();
            assertThat(pid).isNotNull();

            Future<?> reserveFuture = executor.submit(() -> inventoryApi.reserveForOrder(
                orderId,
                List.of(new ReservationLine(PRODUCT_B, 2), new ReservationLine(PRODUCT_A, 3))
            ));

            boolean blockedOnA = false;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (System.nanoTime() < deadline) {
                if (reserveFuture.isDone()) {
                    reserveFuture.get();
                    break;
                }
                Integer waitingCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))",
                    Integer.class,
                    pid
                );
                if (waitingCount != null && waitingCount > 0) {
                    blockedOnA = true;
                    break;
                }
                Thread.sleep(20);
            }
            assertThat(blockedOnA)
                .as("reserveForOrder should block on PRODUCT_A before touching PRODUCT_B")
                .isTrue();

            Long lockedBId = tx.execute(status -> jdbcTemplate.queryForObject(
                "SELECT id FROM stock WHERE product_id = ? FOR UPDATE NOWAIT",
                Long.class,
                PRODUCT_B
            ));
            assertThat(lockedBId).isNotNull();

            releaseBlocker.countDown();
            blockerFuture.get(10, TimeUnit.SECONDS);
            reserveFuture.get(10, TimeUnit.SECONDS);
        } finally {
            releaseBlocker.countDown();
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }

        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(7);
        assertThat(quantityOnHand(PRODUCT_B)).isEqualTo(8);
        assertThat(version(PRODUCT_A)).isEqualTo(1);
        assertThat(version(PRODUCT_B)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM reservations WHERE order_id = ? AND status = 'ACTIVE'", Integer.class, orderId
        )).isEqualTo(2);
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
