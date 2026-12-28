package com.hassan.GrocerFlow.inventory.internal;

import com.hassan.GrocerFlow.TestcontainersConfiguration;
import com.hassan.GrocerFlow.inventory.InventoryApi;
import com.hassan.GrocerFlow.inventory.ReservationLine;
import com.hassan.GrocerFlow.shared.ConflictException;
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

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Service-level and concurrency tests for {@link InventoryApi#releaseForOrder} (ADR-007, P1-D3).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class InventoryReleaseAndDeltaTests {

    private static final long PRODUCT_A = 2001L;
    private static final long PRODUCT_B = 2002L;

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
    void releaseForOrder_invalidInput_throwsIllegalArgumentAndWritesNothing() {
        UUID orderId = UUID.randomUUID();
        String tooLongReference = "R".repeat(101);

        assertThatThrownBy(() -> inventoryApi.releaseForOrder(null, "CANCEL:" + orderId))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> inventoryApi.releaseForOrder(orderId, null))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> inventoryApi.releaseForOrder(orderId, "   "))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> inventoryApi.releaseForOrder(orderId, tooLongReference))
            .isInstanceOf(IllegalArgumentException.class);

        assertThat(count("reservations")).isZero();
        assertThat(count("stock_movements")).isZero();
        assertThat(count("stock")).isZero();
    }

    @Test
    void releaseForOrder_activeMultiProductOrder_releasesAllIncrementsStockAndHoldsInvariantI2() {
        insertStockWithLedger(PRODUCT_A, 10);
        insertStockWithLedger(PRODUCT_B, 8);
        UUID orderId = UUID.randomUUID();

        // Reserve in descending product order to prove release handles unsorted reservations.
        inventoryApi.reserveForOrder(
            orderId,
            List.of(new ReservationLine(PRODUCT_B, 2), new ReservationLine(PRODUCT_A, 3))
        );
        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(7);
        assertThat(quantityOnHand(PRODUCT_B)).isEqualTo(6);
        assertThat(version(PRODUCT_A)).isEqualTo(1);
        assertThat(version(PRODUCT_B)).isEqualTo(1);

        String expectedRef = "CANCEL:" + orderId;
        inventoryApi.releaseForOrder(orderId, "  " + expectedRef + "  ");

        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(10);
        assertThat(quantityOnHand(PRODUCT_B)).isEqualTo(8);
        assertThat(version(PRODUCT_A)).isEqualTo(2);
        assertThat(version(PRODUCT_B)).isEqualTo(2);

        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM reservations WHERE order_id = ? AND status = 'RELEASED' AND released_at IS NOT NULL",
            Integer.class, orderId
        )).isEqualTo(2);

        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE type = 'RELEASE' AND reference = ?",
            Integer.class, expectedRef
        )).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT quantity_delta FROM stock_movements WHERE type = 'RELEASE' AND product_id = ? AND reference = ?",
            Integer.class, PRODUCT_A, expectedRef
        )).isEqualTo(3);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT quantity_delta FROM stock_movements WHERE type = 'RELEASE' AND product_id = ? AND reference = ?",
            Integer.class, PRODUCT_B, expectedRef
        )).isEqualTo(2);

        assertLedgerInvariant(PRODUCT_A, 10);
        assertLedgerInvariant(PRODUCT_B, 8);
    }

    @Test
    void releaseForOrder_noActiveReservations_isIdempotentNoOp() {
        UUID unknownOrderId = UUID.randomUUID();
        inventoryApi.releaseForOrder(unknownOrderId, "CANCEL:" + unknownOrderId);
        assertThat(count("reservations")).isZero();
        assertThat(count("stock_movements")).isZero();

        insertStockWithLedger(PRODUCT_A, 10);
        UUID orderId = UUID.randomUUID();
        inventoryApi.reserveForOrder(orderId, List.of(new ReservationLine(PRODUCT_A, 4)));

        inventoryApi.releaseForOrder(orderId, "CANCEL:" + orderId);
        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(10);
        assertThat(version(PRODUCT_A)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE type = 'RELEASE'", Integer.class
        )).isEqualTo(1);

        // Sequential repeat must be a clean no-op.
        inventoryApi.releaseForOrder(orderId, "CANCEL:" + orderId);
        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(10);
        assertThat(version(PRODUCT_A)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE type = 'RELEASE'", Integer.class
        )).isEqualTo(1);
        assertLedgerInvariant(PRODUCT_A, 10);
    }

    @Test
    void releaseForOrder_concurrentDoubleRelease_deterministicConflictAndMultiThreadRace() throws Exception {
        // Part A: deterministic PostgreSQL READ COMMITTED EPQ conflict on PRODUCT_A.
        insertStockWithLedger(PRODUCT_A, 10);
        insertStockWithLedger(PRODUCT_B, 10);
        UUID epqOrderId = UUID.randomUUID();
        inventoryApi.reserveForOrder(
            epqOrderId,
            List.of(new ReservationLine(PRODUCT_A, 3), new ReservationLine(PRODUCT_B, 2))
        );

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch lockedA = new CountDownLatch(1);
        CountDownLatch releaseTx0 = new CountDownLatch(1);
        AtomicReference<Integer> blockerPid = new AtomicReference<>();
        ExecutorService epqExecutor = Executors.newFixedThreadPool(2);
        try {
            Future<?> tx0 = epqExecutor.submit(() -> tx.executeWithoutResult(status -> {
                blockerPid.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                jdbcTemplate.queryForObject(
                    "SELECT id FROM reservations WHERE order_id = ? AND product_id = ? FOR UPDATE",
                    Long.class, epqOrderId, PRODUCT_A
                );
                lockedA.countDown();
                awaitLatch(releaseTx0, "waiting to commit TX0 release on PRODUCT_A");
                jdbcTemplate.update(
                    "UPDATE reservations SET status = 'RELEASED', released_at = now() WHERE order_id = ? AND product_id = ?",
                    epqOrderId, PRODUCT_A
                );
            }));

            assertThat(lockedA.await(5, TimeUnit.SECONDS)).isTrue();
            Future<?> tx1 = epqExecutor.submit(
                () -> inventoryApi.releaseForOrder(epqOrderId, "CANCEL:" + epqOrderId)
            );

            assertThat(waitUntilBlockedBy(blockerPid.get(), tx1, 10)).isTrue();
            releaseTx0.countDown();
            tx0.get(10, TimeUnit.SECONDS);

            assertThatThrownBy(() -> tx1.get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(ConflictException.class);
        } finally {
            releaseTx0.countDown();
            epqExecutor.shutdownNow();
            epqExecutor.awaitTermination(5, TimeUnit.SECONDS);
        }

        // TX1 rolled back completely: no RELEASE movements, no stock increments, PRODUCT_B still ACTIVE.
        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(7);
        assertThat(quantityOnHand(PRODUCT_B)).isEqualTo(8);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE type = 'RELEASE'", Integer.class
        )).isZero();
        assertThat(jdbcTemplate.queryForObject(
            "SELECT status FROM reservations WHERE order_id = ? AND product_id = ?",
            String.class, epqOrderId, PRODUCT_B
        )).isEqualTo("ACTIVE");

        // Part B: 6-thread barrier race on a fresh order.
        cleanDatabase();
        insertStockWithLedger(PRODUCT_A, 10);
        insertStockWithLedger(PRODUCT_B, 8);
        UUID raceOrderId = UUID.randomUUID();
        inventoryApi.reserveForOrder(
            raceOrderId,
            List.of(new ReservationLine(PRODUCT_A, 3), new ReservationLine(PRODUCT_B, 2))
        );

        int threads = 6;
        ExecutorService raceExecutor = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger succeeded = new AtomicInteger();
        AtomicInteger conflicted = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>(threads);
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(raceExecutor.submit(() -> {
                    ready.countDown();
                    awaitLatch(start, "waiting for race barrier");
                    try {
                        inventoryApi.releaseForOrder(raceOrderId, "CANCEL:" + raceOrderId);
                        succeeded.incrementAndGet();
                    } catch (ConflictException e) {
                        conflicted.incrementAndGet();
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            for (Future<?> future : futures) {
                future.get(20, TimeUnit.SECONDS);
            }
        } finally {
            raceExecutor.shutdownNow();
            raceExecutor.awaitTermination(5, TimeUnit.SECONDS);
        }

        assertThat(succeeded.get()).isGreaterThanOrEqualTo(1);
        assertThat(succeeded.get() + conflicted.get()).isEqualTo(threads);
        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(10);
        assertThat(quantityOnHand(PRODUCT_B)).isEqualTo(8);
        assertThat(version(PRODUCT_A)).isEqualTo(2);
        assertThat(version(PRODUCT_B)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE type = 'RELEASE' AND product_id = ?",
            Integer.class, PRODUCT_A
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE type = 'RELEASE' AND product_id = ?",
            Integer.class, PRODUCT_B
        )).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM reservations WHERE order_id = ? AND status = 'RELEASED'",
            Integer.class, raceOrderId
        )).isEqualTo(2);
        assertLedgerInvariant(PRODUCT_A, 10);
        assertLedgerInvariant(PRODUCT_B, 8);
    }

    @Test
    void releaseForOrder_partialFailureMidLoop_rollsBackEarlierProductRelease() throws Exception {
        assertThat(PRODUCT_A).isLessThan(PRODUCT_B);
        insertStockWithLedger(PRODUCT_A, 10);
        insertStockWithLedger(PRODUCT_B, 10);
        UUID orderId = UUID.randomUUID();
        inventoryApi.reserveForOrder(
            orderId,
            List.of(new ReservationLine(PRODUCT_A, 3), new ReservationLine(PRODUCT_B, 4))
        );

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        CountDownLatch lockedB = new CountDownLatch(1);
        CountDownLatch releaseTx0 = new CountDownLatch(1);
        AtomicReference<Integer> blockerPid = new AtomicReference<>();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<?> tx0 = executor.submit(() -> tx.executeWithoutResult(status -> {
                blockerPid.set(jdbcTemplate.queryForObject("SELECT pg_backend_pid()", Integer.class));
                jdbcTemplate.queryForObject(
                    "SELECT id FROM reservations WHERE order_id = ? AND product_id = ? FOR UPDATE",
                    Long.class, orderId, PRODUCT_B
                );
                lockedB.countDown();
                awaitLatch(releaseTx0, "waiting to mark PRODUCT_B released");
                jdbcTemplate.update(
                    "UPDATE reservations SET status = 'RELEASED', released_at = now() WHERE order_id = ? AND product_id = ?",
                    orderId, PRODUCT_B
                );
            }));

            assertThat(lockedB.await(5, TimeUnit.SECONDS)).isTrue();
            Future<?> tx1 = executor.submit(
                () -> inventoryApi.releaseForOrder(orderId, "CANCEL:" + orderId)
            );

            assertThat(waitUntilBlockedBy(blockerPid.get(), tx1, 10)).isTrue();
            releaseTx0.countDown();
            tx0.get(10, TimeUnit.SECONDS);

            assertThatThrownBy(() -> tx1.get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(ConflictException.class);
        } finally {
            releaseTx0.countDown();
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }

        // PRODUCT_A must be completely rolled back to ACTIVE with original stock & version.
        assertThat(jdbcTemplate.queryForObject(
            "SELECT status FROM reservations WHERE order_id = ? AND product_id = ?",
            String.class, orderId, PRODUCT_A
        )).isEqualTo("ACTIVE");
        assertThat(jdbcTemplate.queryForObject(
            "SELECT released_at FROM reservations WHERE order_id = ? AND product_id = ?",
            Timestamp.class, orderId, PRODUCT_A
        )).isNull();
        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(7);
        assertThat(version(PRODUCT_A)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM stock_movements WHERE type = 'RELEASE'", Integer.class
        )).isZero();
        assertLedgerInvariant(PRODUCT_A, 7);
    }

    @Test
    void releaseForOrder_bumpsStockVersion_soStaleManualMovementFailsInsteadOfLosingUpdate() throws Exception {
        insertStockWithLedger(PRODUCT_A, 10);
        UUID orderId = UUID.randomUUID();
        inventoryApi.reserveForOrder(orderId, List.of(new ReservationLine(PRODUCT_A, 3)));
        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(7);
        assertThat(version(PRODUCT_A)).isEqualTo(1);

        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            assertThatThrownBy(() -> tx.executeWithoutResult(status -> {
                Stock stale = stockRepository.findByProductId(PRODUCT_A).orElseThrow();
                assertThat(stale.getVersion()).isEqualTo(1);

                try {
                    executor.submit(
                        () -> inventoryApi.releaseForOrder(orderId, "CANCEL:" + orderId)
                    ).get(10, TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }

                stale.applyDelta(-2);
                stockRepository.saveAndFlush(stale);
            })).isInstanceOf(ObjectOptimisticLockingFailureException.class);
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }

        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(10);
        assertThat(version(PRODUCT_A)).isEqualTo(2);
        assertLedgerInvariant(PRODUCT_A, 10);
    }

    @Test
    void releaseForOrder_locksStockInAscendingProductIdOrder() throws Exception {
        assertThat(PRODUCT_A).isLessThan(PRODUCT_B);
        insertStockWithLedger(PRODUCT_A, 10);
        insertStockWithLedger(PRODUCT_B, 10);
        UUID orderId = UUID.randomUUID();
        inventoryApi.reserveForOrder(
            orderId,
            List.of(new ReservationLine(PRODUCT_B, 2), new ReservationLine(PRODUCT_A, 3))
        );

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
                    Long.class, PRODUCT_A
                );
                blockerLockedA.countDown();
                awaitLatch(releaseBlocker, "waiting to release blocker lock on PRODUCT_A");
            }));

            assertThat(blockerLockedA.await(5, TimeUnit.SECONDS)).isTrue();
            Future<?> releaseFuture = executor.submit(
                () -> inventoryApi.releaseForOrder(orderId, "CANCEL:" + orderId)
            );

            assertThat(waitUntilBlockedBy(blockerPid.get(), releaseFuture, 10))
                .as("releaseForOrder should block on PRODUCT_A before touching PRODUCT_B")
                .isTrue();

            Long lockedBId = tx.execute(status -> jdbcTemplate.queryForObject(
                "SELECT id FROM stock WHERE product_id = ? FOR UPDATE NOWAIT",
                Long.class, PRODUCT_B
            ));
            assertThat(lockedBId).isNotNull();

            releaseBlocker.countDown();
            blockerFuture.get(10, TimeUnit.SECONDS);
            releaseFuture.get(10, TimeUnit.SECONDS);
        } finally {
            releaseBlocker.countDown();
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }

        assertThat(quantityOnHand(PRODUCT_A)).isEqualTo(10);
        assertThat(quantityOnHand(PRODUCT_B)).isEqualTo(10);
        assertThat(version(PRODUCT_A)).isEqualTo(2);
        assertThat(version(PRODUCT_B)).isEqualTo(2);
        assertLedgerInvariant(PRODUCT_A, 10);
        assertLedgerInvariant(PRODUCT_B, 10);
    }

    private void insertStockWithLedger(long productId, int quantity) {
        Long stockId = jdbcTemplate.queryForObject(
            "INSERT INTO stock (product_id, quantity_on_hand) VALUES (?, ?) RETURNING id",
            Long.class, productId, quantity
        );
        jdbcTemplate.update(
            "INSERT INTO stock_movements (stock_id, product_id, type, quantity_delta, reference) VALUES (?, ?, 'IN', ?, ?)",
            stockId, productId, quantity, "INIT:" + productId
        );
    }

    private void assertLedgerInvariant(long productId, int expectedQuantity) {
        Integer deltaSum = jdbcTemplate.queryForObject(
            "SELECT COALESCE(SUM(quantity_delta), 0) FROM stock_movements WHERE product_id = ?",
            Integer.class, productId
        );
        assertThat(quantityOnHand(productId)).isEqualTo(expectedQuantity);
        assertThat(deltaSum).isEqualTo(expectedQuantity);
    }

    private boolean waitUntilBlockedBy(Integer blockerPid, Future<?> waitingFuture, long timeoutSeconds) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            if (waitingFuture.isDone()) {
                waitingFuture.get();
                return false;
            }
            Integer waitingCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))",
                Integer.class, blockerPid
            );
            if (waitingCount != null && waitingCount > 0) {
                return true;
            }
            Thread.sleep(20);
        }
        return false;
    }

    private static void awaitLatch(CountDownLatch latch, String description) {
        try {
            if (!latch.await(15, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out " + description);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private int quantityOnHand(long productId) {
        return jdbcTemplate.queryForObject(
            "SELECT quantity_on_hand FROM stock WHERE product_id = ?", Integer.class, productId
        );
    }

    private long version(long productId) {
        return jdbcTemplate.queryForObject(
            "SELECT version FROM stock WHERE product_id = ?", Long.class, productId
        );
    }

    private int count(String table) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
    }
}
